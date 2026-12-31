package org.microduck.companion.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

data class CachedLiteRtModel(
  val file: File,
  val name: String,
  val sizeMb: Long,
)

data class LocalInferenceResult(
  val ok: Boolean,
  val reply: String,
  val ttftMs: Long = 0L,
  val totalMs: Long = 0L,
  val backendUsed: String = "none",
  val modelName: String = "",
)

/**
 * Real on-device LiteRT-LM 0.21.0 runtime for Gemma 4 E2B (NPU/GPU) and
 * Gemma 4 E4B (Multimodal Vision + Audio + Text on Android NPU / GPU / CPU).
 */
class LiteRtLmRunner(private val context: Context) {
  private val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
  private val engineLock = Any()
  @Volatile private var engine: Engine? = null
  @Volatile private var loadedPath: String? = null
  @Volatile private var loadedWithVision: Boolean = false
  @Volatile private var activeBackend: String = "none"

  fun isRuntimeLinked(): Boolean = try {
    Engine::class.java.name.contains("litertlm")
  } catch (_: Throwable) {
    false
  }

  fun listCachedModels(): List<CachedLiteRtModel> =
    modelsDir.listFiles()
      ?.filter { it.isFile && (it.name.endsWith(".litertlm", ignoreCase = true) || it.name.endsWith(".task", ignoreCase = true)) }
      ?.sortedBy { it.name }
      ?.map { CachedLiteRtModel(it, it.name, it.length() / (1024L * 1024L)) }
      ?: emptyList()

  suspend fun importFromSaf(uri: Uri, onProgress: (String) -> Unit = {}): CachedLiteRtModel? =
    withContext(Dispatchers.IO) {
      var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "model.litertlm"
      var expectedSize = 0L
      context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) {
          val ni = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
          val si = c.getColumnIndex(android.provider.OpenableColumns.SIZE)
          if (ni >= 0) displayName = c.getString(ni) ?: displayName
          if (si >= 0) expectedSize = c.getLong(si)
        }
      }
      val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
      val target = File(modelsDir, safeName)
      val tmp = File(modelsDir, "$safeName.part")
      onProgress("Importiere $safeName (${expectedSize / (1024L * 1024L)} MiB) in lokalen App-Cache…")

      val inp = context.contentResolver.openInputStream(uri) ?: return@withContext null
      var copied = 0L
      var lastReport = 0L
      inp.use { stream ->
        FileOutputStream(tmp).use { out ->
          val buf = ByteArray(256 * 1024)
          while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            copied += n
            val now = System.currentTimeMillis()
            if (now - lastReport > 400L) {
              lastReport = now
              val mb = copied / (1024L * 1024L)
              val pct = if (expectedSize > 0) " (${(copied * 100 / expectedSize)}%)" else ""
              onProgress("Kopiere $safeName: $mb MiB$pct…")
            }
          }
        }
      }
      if (target.exists()) target.delete()
      tmp.renameTo(target)
      CachedLiteRtModel(target, target.name, target.length() / (1024L * 1024L))
    }

  suspend fun clearCachedModels(): Int = withContext(Dispatchers.IO) {
    closeEngine()
    var count = 0
    modelsDir.listFiles()?.forEach { f ->
      if (f.delete()) count++
    }
    count
  }

  private fun ensureInitialized(modelFile: File, needVision: Boolean): String = synchronized(engineLock) {
    if (engine != null && loadedPath == modelFile.absolutePath && (!needVision || loadedWithVision)) {
      return activeBackend
    }
    closeEngine()
    val lower = modelFile.name.lowercase()
    val isTensorNpu = lower.contains("tensor_g6") || lower.contains("tensor_g5") || lower.contains("_npu")
    val candidates = if (isTensorNpu) {
      listOf(
        "GOOGLE_TENSOR" to Backend.GOOGLE_TENSOR(),
        "NPU" to Backend.NPU(context.applicationInfo.nativeLibraryDir),
        "GPU" to Backend.GPU(),
        "CPU" to Backend.CPU(),
      )
    } else {
      listOf(
        "GPU" to Backend.GPU(),
        "CPU" to Backend.CPU(),
      )
    }
    val visionBackends: List<Backend?> = if (needVision) listOf(Backend.GPU(), Backend.CPU()) else listOf(null)
    var lastError: Throwable? = null
    for ((label, backend) in candidates) {
      for (vBackend in visionBackends) {
        try {
          val cfg = EngineConfig(
            modelPath = modelFile.absolutePath,
            backend = backend,
            visionBackend = vBackend,
            cacheDir = context.cacheDir.absolutePath,
          )
          val eng = Engine(cfg)
          eng.initialize()
          engine = eng
          loadedPath = modelFile.absolutePath
          loadedWithVision = vBackend != null
          activeBackend = if (vBackend != null) "$label+Vision(${vBackend.name})" else label
          return activeBackend
        } catch (t: Throwable) {
          lastError = t
        }
      }
    }
    throw IllegalStateException(
      "LiteRT-LM Initialisierung fehlgeschlagen (${lastError?.message ?: "unbekannt"}).",
      lastError,
    )
  }

  suspend fun generate(
    modelFile: File,
    systemPrompt: String,
    userText: String,
    imageJpegBytes: ByteArray? = null,
    onDelta: (String) -> Unit = {},
  ): LocalInferenceResult = withContext(Dispatchers.IO) {
    if (!modelFile.exists() || modelFile.length() == 0L) {
      return@withContext LocalInferenceResult(
        ok = false,
        reply = "Modelldatei ${modelFile.name} nicht gefunden.",
        modelName = modelFile.name,
      )
    }
    val t0 = System.nanoTime()
    try {
      val backendLabel = ensureInitialized(modelFile, needVision = imageJpegBytes != null)
      val eng = engine ?: error("Engine nicht bereit.")
      val convCfg = ConversationConfig(
        systemInstruction = Contents.of(systemPrompt),
      )
      val sb = StringBuilder()
      var ttftMs = 0L
      eng.createConversation(convCfg).use { conv ->
        val flow = if (imageJpegBytes != null) {
          conv.sendMessageStream(
            Contents.of(
              Content.ImageBytes(imageJpegBytes),
              Content.Text(userText),
            )
          )
        } else {
          conv.sendMessageStream(userText)
        }
        flow.collect { chunk ->
          val txt = chunk.toString()
          if (txt.isNotEmpty()) {
            if (ttftMs == 0L) {
              ttftMs = (System.nanoTime() - t0) / 1_000_000L
            }
            sb.append(txt)
            onDelta(sb.toString())
          }
        }
      }
      val totalMs = (System.nanoTime() - t0) / 1_000_000L
      LocalInferenceResult(
        ok = true,
        reply = sb.toString().trim().ifEmpty { "(Leere Antwort)" },
        ttftMs = ttftMs,
        totalMs = totalMs,
        backendUsed = backendLabel,
        modelName = modelFile.name,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (t: Throwable) {
      val totalMs = (System.nanoTime() - t0) / 1_000_000L
      LocalInferenceResult(
        ok = false,
        reply = "LiteRT-LM Fehler (${modelFile.name}): ${t.message ?: t.javaClass.simpleName}",
        totalMs = totalMs,
        backendUsed = activeBackend,
        modelName = modelFile.name,
      )
    }
  }

  /** Decodes a photo URI to compact JPEG bytes strictly in RAM for offline Gemma 4 Vision. */
  suspend fun decodeUriToJpegBytes(uri: Uri, maxDim: Int = 512): ByteArray? = withContext(Dispatchers.IO) {
    try {
      val src = ImageDecoder.createSource(context.contentResolver, uri)
      val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = max(info.size.width, info.size.height)
        if (longest > maxDim) {
          val scale = maxDim.toFloat() / longest.toFloat()
          decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
        }
      }
      try {
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
        baos.toByteArray()
      } finally {
        if (!bmp.isRecycled) bmp.recycle()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Throwable) {
      null
    }
  }

  fun closeEngine() = synchronized(engineLock) {
    try {
      engine?.close()
    } catch (_: Throwable) {
    }
    engine = null
    loadedPath = null
    loadedWithVision = false
    activeBackend = "none"
  }
}
