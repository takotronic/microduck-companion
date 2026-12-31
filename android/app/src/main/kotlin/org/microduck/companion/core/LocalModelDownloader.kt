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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class LocalModelKind {
  LLM_LITERT,
  FACE_ONNX,
}

data class DownloadableLocalModel(
  val id: String,
  val titleDe: String,
  val fileName: String,
  val targetSubDir: String,
  val url: String,
  val expectedBytes: Long,
  val minRamGb: Int,
  val license: String,
  val kind: LocalModelKind,
  val descriptionDe: String = "",
  val wifiHintDe: String = "WLAN empfohlen",
)

data class ModelDownloadState(
  val modelId: String,
  val installed: Boolean,
  val installedBytes: Long,
  val downloading: Boolean,
  val downloadedBytes: Long,
  val totalBytes: Long,
  val progressPct: Int,
  val speedMbPerSec: Float,
  val statusMessage: String,
  val error: String? = null,
)

/**
 * Curated, verified, ungated HTTPS catalog of on-device AI models that users can download
 * directly inside the Android app after explicit consent (no PC, no ADB, no manual scripts).
 */
object LocalModelCatalog {
  val models: List<DownloadableLocalModel> = listOf(
    DownloadableLocalModel(
      id = "gemma-4-e2b",
      titleDe = "Gemma 4 E2B (Empfohlen · Schnell & kompakt)",
      fileName = "gemma-4-E2B-it.litertlm",
      targetSubDir = "models",
      url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
      expectedBytes = 2_481_831_936L,
      minRamGb = 6,
      license = "Gemma Terms / Apache-2.0",
      kind = LocalModelKind.LLM_LITERT,
      descriptionDe = "100 % lokales Sprach- & Kamera-KI-Modell für fast alle aktuellen Smartphones.",
      wifiHintDe = "WLAN empfohlen (~2,48 GB)",
    ),
    DownloadableLocalModel(
      id = "gemma-4-e4b",
      titleDe = "Gemma 4 E4B (Höchste Qualität · 12+ GB RAM)",
      fileName = "gemma-4-E4B-it.litertlm",
      targetSubDir = "models",
      url = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
      expectedBytes = 3_486_040_064L,
      minRamGb = 12,
      license = "Gemma Terms / Apache-2.0",
      kind = LocalModelKind.LLM_LITERT,
      descriptionDe = "Maximale Sprach- & Vision-Qualität komplett offline auf Flaggschiff-Geräten.",
      wifiHintDe = "WLAN empfohlen (~3,49 GB)",
    ),
    DownloadableLocalModel(
      id = "sface-onnx",
      titleDe = "SFace 128-D Gesichtserkennung (Optional · Lokal)",
      fileName = "face_recognition_sface_2021dec.onnx",
      targetSubDir = "face_models",
      url = "https://github.com/opencv/opencv_zoo/raw/main/models/face_recognition_sface/face_recognition_sface_2021dec.onnx",
      expectedBytes = 38_696_353L,
      minRamGb = 4,
      license = "Apache-2.0",
      kind = LocalModelKind.FACE_ONNX,
      descriptionDe = "Erkennt vertraute Personen 100 % lokal auf dem Gerät ohne Cloud-Upload.",
      wifiHintDe = "Schneller Download (~38,7 MB)",
    ),
  )

  fun findById(modelId: String): DownloadableLocalModel? =
    models.firstOrNull { it.id == modelId }

  fun formatSizeDe(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
      safe >= 1_000_000_000L -> String.format(Locale.GERMAN, "%.2f GB", safe / 1_000_000_000.0)
      safe >= 1_000_000L -> String.format(Locale.GERMAN, "%.1f MB", safe / 1_000_000.0)
      safe >= 1_000L -> String.format(Locale.GERMAN, "%.0f KB", safe / 1_000.0)
      else -> "$safe B"
    }
  }
}

/**
 * Consent-gated, resumable HTTPS downloader for on-device LiteRT-LM and ONNX models.
 * Takes a plain [File] root so JVM unit tests run without Android Context.
 */
class LocalModelDownloader(
  private val filesDir: File,
  private val httpClient: OkHttpClient = defaultHttpClient(),
) {
  constructor(context: Context) : this(context.filesDir)

  companion object {
    const val STORAGE_HEADROOM_BYTES: Long = 256L * 1024L * 1024L
    private const val MAX_REDIRECTS = 8
    private const val PROGRESS_INTERVAL_MS = 250L
    private const val BUFFER_BYTES = 64 * 1024

    val SAFE_FILENAME_REGEX: Regex = Regex("^[A-Za-z0-9._-]+$")

    val ALLOWED_HOSTS: Set<String> = setOf(
      "huggingface.co",
      "cdn-lfs.huggingface.co",
      "cdn-lfs-us-1.huggingface.co",
      "cdn-lfs-eu-1.huggingface.co",
      "github.com",
      "raw.githubusercontent.com",
      "objects.githubusercontent.com",
      "release-assets.githubusercontent.com",
    )

    /** Strict HTTPS-only check against the verified primary host allowlist. */
    fun isAllowedUrl(url: String): Boolean {
      val parsed = url.trim().toHttpUrlOrNull() ?: return false
      if (!parsed.isHttps) return false
      if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
      val host = parsed.host.lowercase(Locale.ROOT)
      return host in ALLOWED_HOSTS
    }

    /**
     * Redirect-hop validator: enforces HTTPS and verified allowlist hosts, plus HuggingFace's
     * official `*.hf.co` CDN redirect target used by `huggingface.co/.../resolve/main/...`.
     */
    internal fun isAllowedRedirectUrl(url: String): Boolean {
      val parsed = url.trim().toHttpUrlOrNull() ?: return false
      if (!parsed.isHttps) return false
      if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
      val host = parsed.host.lowercase(Locale.ROOT)
      return host in ALLOWED_HOSTS || host.endsWith(".hf.co")
    }

    fun isSafeFileName(name: String): Boolean =
      name.isNotBlank() && !name.contains("..") && SAFE_FILENAME_REGEX.matches(name)

    fun isSafeSubDir(subDir: String): Boolean =
      subDir.isNotBlank() && !subDir.contains("..") && SAFE_FILENAME_REGEX.matches(subDir)

    private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
      .connectTimeout(25, TimeUnit.SECONDS)
      .readTimeout(60, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .followRedirects(false)
      .followSslRedirects(false)
      .retryOnConnectionFailure(true)
      .build()
  }

  fun availableStorageBytes(): Long = try {
    if (!filesDir.exists()) filesDir.mkdirs()
    filesDir.usableSpace
  } catch (_: Throwable) {
    0L
  }

  fun targetFileFor(model: DownloadableLocalModel): File {
    require(isSafeSubDir(model.targetSubDir)) { "Ungültiger Zielordner: ${model.targetSubDir}" }
    require(isSafeFileName(model.fileName)) { "Ungültiger Dateiname: ${model.fileName}" }
    val dir = File(filesDir, model.targetSubDir)
    val file = File(dir, model.fileName)
    val rootCanonical = filesDir.canonicalFile
    val fileCanonical = file.canonicalFile
    require(fileCanonical.path.startsWith(rootCanonical.path + File.separator)) {
      "Pfad-Traversal blockiert: ${model.targetSubDir}/${model.fileName}"
    }
    return file
  }

  fun partFileFor(model: DownloadableLocalModel): File {
    val target = targetFileFor(model)
    return File(target.parentFile, "${target.name}.part")
  }

  fun inspectModel(model: DownloadableLocalModel): ModelDownloadState {
    val target = targetFileFor(model)
    val part = partFileFor(model)
    val minInstalledBytes = if (model.expectedBytes > 0L) {
      (model.expectedBytes * 90L) / 100L
    } else {
      1L
    }

    if (target.isFile && target.length() >= minInstalledBytes) {
      val size = target.length()
      return ModelDownloadState(
        modelId = model.id,
        installed = true,
        installedBytes = size,
        downloading = false,
        downloadedBytes = size,
        totalBytes = size,
        progressPct = 100,
        speedMbPerSec = 0f,
        statusMessage = "Installiert & bereit (${LocalModelCatalog.formatSizeDe(size)})",
      )
    }

    if (part.isFile && part.length() > 0L) {
      val partial = part.length()
      val total = maxOf(model.expectedBytes, partial)
      val pct = if (total > 0L) ((partial * 100L) / total).toInt().coerceIn(0, 99) else 0
      return ModelDownloadState(
        modelId = model.id,
        installed = false,
        installedBytes = 0L,
        downloading = false,
        downloadedBytes = partial,
        totalBytes = total,
        progressPct = pct,
        speedMbPerSec = 0f,
        statusMessage = "Pausiert (${LocalModelCatalog.formatSizeDe(partial)} / ${LocalModelCatalog.formatSizeDe(total)}) – fortsetzbar",
      )
    }

    return ModelDownloadState(
      modelId = model.id,
      installed = false,
      installedBytes = 0L,
      downloading = false,
      downloadedBytes = 0L,
      totalBytes = model.expectedBytes,
      progressPct = 0,
      speedMbPerSec = 0f,
      statusMessage = "Nicht heruntergeladen (${LocalModelCatalog.formatSizeDe(model.expectedBytes)})",
    )
  }

  fun inspectCatalog(): List<ModelDownloadState> =
    LocalModelCatalog.models.map { inspectModel(it) }

  fun deleteModel(model: DownloadableLocalModel): Boolean {
    return try {
      val target = targetFileFor(model)
      val part = partFileFor(model)
      var deletedAny = false
      if (target.exists() && target.delete()) deletedAny = true
      if (part.exists() && part.delete()) deletedAny = true
      deletedAny || (!target.exists() && !part.exists())
    } catch (_: Throwable) {
      false
    }
  }

  suspend fun downloadModel(
    model: DownloadableLocalModel,
    userConsentConfirmed: Boolean,
    onProgress: (ModelDownloadState) -> Unit = {},
  ): Result<File> = withContext(Dispatchers.IO) {
    if (!userConsentConfirmed) {
      val err = "Download erfordert deine ausdrückliche Freigabe."
      onProgress(
        inspectModel(model).copy(
          downloading = false,
          statusMessage = err,
          error = err,
        ),
      )
      return@withContext Result.failure(SecurityException(err))
    }

    if (!isAllowedUrl(model.url)) {
      val err = "Unsichere oder nicht freigegebene Download-URL blockiert."
      onProgress(
        ModelDownloadState(
          modelId = model.id,
          installed = false,
          installedBytes = 0L,
          downloading = false,
          downloadedBytes = 0L,
          totalBytes = model.expectedBytes,
          progressPct = 0,
          speedMbPerSec = 0f,
          statusMessage = err,
          error = err,
        ),
      )
      return@withContext Result.failure(SecurityException(err))
    }

    if (!isSafeFileName(model.fileName) || !isSafeSubDir(model.targetSubDir)) {
      val err = "Ungültiger Dateiname oder Zielordner blockiert."
      return@withContext Result.failure(SecurityException(err))
    }

    val targetFile = try {
      targetFileFor(model)
    } catch (t: Throwable) {
      return@withContext Result.failure(SecurityException(t.message ?: "Pfadprüfung fehlgeschlagen"))
    }
    val partFile = partFileFor(model)
    targetFile.parentFile?.mkdirs()

    val minCompleteBytes = if (model.expectedBytes > 0L) (model.expectedBytes * 95L) / 100L else 1L
    if (targetFile.isFile && targetFile.length() >= minCompleteBytes) {
      val ready = inspectModel(model)
      onProgress(ready)
      return@withContext Result.success(targetFile)
    }

    var existingPartBytes = if (partFile.isFile) partFile.length() else 0L
    if (model.expectedBytes > 0L && existingPartBytes > model.expectedBytes + (64L * 1024L * 1024L)) {
      partFile.delete()
      existingPartBytes = 0L
    }

    val remainingBytes = (model.expectedBytes - existingPartBytes).coerceAtLeast(0L)
    val requiredFreeBytes = remainingBytes + STORAGE_HEADROOM_BYTES
    val freeBytes = availableStorageBytes()
    if (freeBytes < requiredFreeBytes) {
      val err = "Zu wenig freier Speicher: Benötigt ${LocalModelCatalog.formatSizeDe(requiredFreeBytes)}, " +
        "verfügbar ${LocalModelCatalog.formatSizeDe(freeBytes)}."
      onProgress(
        ModelDownloadState(
          modelId = model.id,
          installed = false,
          installedBytes = 0L,
          downloading = false,
          downloadedBytes = existingPartBytes,
          totalBytes = model.expectedBytes,
          progressPct = if (model.expectedBytes > 0L) ((existingPartBytes * 100L) / model.expectedBytes).toInt().coerceIn(0, 99) else 0,
          speedMbPerSec = 0f,
          statusMessage = err,
          error = err,
        ),
      )
      return@withContext Result.failure(IOException(err))
    }

    onProgress(
      ModelDownloadState(
        modelId = model.id,
        installed = false,
        installedBytes = 0L,
        downloading = true,
        downloadedBytes = existingPartBytes,
        totalBytes = model.expectedBytes,
        progressPct = if (model.expectedBytes > 0L) ((existingPartBytes * 100L) / model.expectedBytes).toInt().coerceIn(0, 99) else 0,
        speedMbPerSec = 0f,
        statusMessage = if (existingPartBytes > 0L) "Verbinde zum Fortsetzen…" else "Verbinde über HTTPS…",
      ),
    )

    try {
      val response = executeWithSafeRedirects(model.url, existingPartBytes)
      response.use { resp ->
        val code = resp.code
        if (code == 416 && partFile.isFile && partFile.length() >= minCompleteBytes) {
          // Already complete in .part file
          val finalized = promotePartToTarget(partFile, targetFile)
          val doneState = inspectModel(model)
          onProgress(doneState)
          return@withContext Result.success(finalized)
        }
        if (code != 200 && code != 206) {
          val err = "Server antwortete mit HTTP $code beim Laden von ${model.fileName}."
          onProgress(inspectModel(model).copy(downloading = false, statusMessage = err, error = err))
          return@withContext Result.failure(IOException(err))
        }

        val body = resp.body ?: run {
          val err = "Leere Server-Antwort für ${model.fileName}."
          onProgress(inspectModel(model).copy(downloading = false, statusMessage = err, error = err))
          return@withContext Result.failure(IOException(err))
        }

        val append = (code == 206 && existingPartBytes > 0L)
        var downloaded = if (append) existingPartBytes else 0L
        val contentLength = body.contentLength()
        val totalBytes = when {
          append && contentLength > 0L -> existingPartBytes + contentLength
          !append && contentLength > 0L -> contentLength
          else -> model.expectedBytes
        }.coerceAtLeast(1L)

        var lastReportMs = System.currentTimeMillis()
        var lastReportBytes = downloaded
        val buffer = ByteArray(BUFFER_BYTES)

        body.byteStream().use { input ->
          FileOutputStream(partFile, append).use { output ->
            while (true) {
              currentCoroutineContext().ensureActive()
              val read = input.read(buffer)
              if (read <= 0) break
              output.write(buffer, 0, read)
              downloaded += read

              val now = System.currentTimeMillis()
              val dtMs = now - lastReportMs
              if (dtMs >= PROGRESS_INTERVAL_MS) {
                val deltaBytes = (downloaded - lastReportBytes).coerceAtLeast(0L)
                val speedMbPerSec = (deltaBytes.toFloat() / (1024f * 1024f)) / (dtMs.toFloat() / 1000f)
                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                onProgress(
                  ModelDownloadState(
                    modelId = model.id,
                    installed = false,
                    installedBytes = 0L,
                    downloading = true,
                    downloadedBytes = downloaded,
                    totalBytes = totalBytes,
                    progressPct = pct,
                    speedMbPerSec = speedMbPerSec,
                    statusMessage = "Lädt ${LocalModelCatalog.formatSizeDe(downloaded)} / ${LocalModelCatalog.formatSizeDe(totalBytes)}…",
                  ),
                )
                lastReportMs = now
                lastReportBytes = downloaded
              }
            }
            output.flush()
          }
        }
      }

      currentCoroutineContext().ensureActive()
      val finalLen = partFile.length()
      if (model.expectedBytes > 0L && finalLen < minCompleteBytes) {
        val err = "Download unvollständig (${LocalModelCatalog.formatSizeDe(finalLen)} von ${LocalModelCatalog.formatSizeDe(model.expectedBytes)}) – tippe erneut zum Fortsetzen."
        onProgress(inspectModel(model).copy(downloading = false, statusMessage = err, error = err))
        return@withContext Result.failure(IOException(err))
      }

      val finalFile = promotePartToTarget(partFile, targetFile)
      val installedState = inspectModel(model)
      onProgress(installedState)
      Result.success(finalFile)
    } catch (ce: CancellationException) {
      // Preserve .part file cleanly so user can resume later!
      onProgress(inspectModel(model))
      throw ce
    } catch (t: Throwable) {
      val err = t.message ?: "Download fehlgeschlagen (${t.javaClass.simpleName})."
      onProgress(inspectModel(model).copy(downloading = false, statusMessage = err, error = err))
      Result.failure(t)
    }
  }

  private fun executeWithSafeRedirects(initialUrl: String, resumeOffset: Long): okhttp3.Response {
    var currentUrl = initialUrl
    var hops = 0
    while (hops <= MAX_REDIRECTS) {
      val valid = if (hops == 0) isAllowedUrl(currentUrl) else isAllowedRedirectUrl(currentUrl)
      if (!valid) {
        throw SecurityException("Weiterleitung auf nicht freigegebene URL blockiert: $currentUrl")
      }
      val reqBuilder = Request.Builder()
        .url(currentUrl)
        .header("User-Agent", "Microduck-Android/4.1.0")
      if (resumeOffset > 0L) {
        reqBuilder.header("Range", "bytes=$resumeOffset-")
      }
      val resp = httpClient.newCall(reqBuilder.build()).execute()
      val isRedirect = resp.code in listOf(301, 302, 303, 307, 308)
      if (!isRedirect) return resp

      val location = resp.header("Location")
      resp.close()
      if (location.isNullOrBlank()) {
        throw IOException("HTTP ${resp.code} Weiterleitung ohne Ziel-Header.")
      }
      val baseHttpUrl = currentUrl.toHttpUrlOrNull()
        ?: throw SecurityException("Ungültige Basis-URL.")
      val resolved = baseHttpUrl.resolve(location)?.toString()
        ?: throw SecurityException("Ungültige Weiterleitungs-URL.")
      currentUrl = resolved
      hops++
    }
    throw IOException("Zu viele HTTP-Weiterleitungen (>$MAX_REDIRECTS).")
  }

  private fun promotePartToTarget(partFile: File, targetFile: File): File {
    if (targetFile.exists()) targetFile.delete()
    if (!partFile.renameTo(targetFile)) {
      partFile.copyTo(targetFile, overwrite = true)
      partFile.delete()
    }
    return targetFile
  }
}
