package org.microduck.companion.core

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TtsProbeResult(
  val ok: Boolean,
  val voiceName: String,
  val offlineOnly: Boolean,
  val synthesisMs: Long,
  val wavBytes: Int,
  val detail: String,
)

/**
 * Strictly offline multi-language TTS synthesis to PCM WAV bytes in memory.
 * Temporary file is deleted immediately after reading.
 * Supports dynamic locale switching (`de-DE`, `en-US`, `fr-FR`, `es-ES`, `zh-CN`) and
 * safe concurrent utterance tracking keyed by `utteranceId`.
 */
class OfflineGermanTts(private val context: Context) {
  private data class UtteranceCallbacks(
    val onStart: () -> Unit = {},
    val onDone: () -> Unit = {},
    val onError: () -> Unit = {},
  )

  private var tts: TextToSpeech? = null
  private var readyDeferred: CompletableDeferred<Boolean>? = null
  @Volatile private var currentLocaleTag: String = "de-DE"
  private var selectedVoiceName: String = "unbekannt"
  private var selectedOffline: Boolean = false
  private var availableOfflineDeVoices: List<String> = emptyList()
  private val utteranceMap = ConcurrentHashMap<String, UtteranceCallbacks>()

  /** Scores offline voices for the requested locale, preferring natural high-quality voices. */
  private fun scoreOfflineVoice(name: String, quality: Int, targetLocaleTag: String): Int {
    val n = name.lowercase(Locale.ROOT)
    val tagLower = targetLocaleTag.lowercase(Locale.ROOT)
    var score = quality
    if (n.contains(tagLower)) score += 4000
    if (tagLower.startsWith("de")) {
      // Known Google TTS High German female voices (Pixel Speech Services)
      val femaleHints = listOf("-deb-", "-nfh-", "-sfg-", "-deba-", "female", "frau")
      if (femaleHints.any { n.contains(it) }) score += 3000
      // Deprioritize known male or neutral/robotic German voice IDs
      val maleHints = listOf("-deg-", "-dba-", "-star04-", "male", "mann")
      if (maleHints.any { n.contains(it) }) score -= 2500
    }
    return score
  }

  fun currentVoiceName(): String = selectedVoiceName
  fun currentLanguageTag(): String = currentLocaleTag
  fun listOfflineGermanVoices(): List<String> = availableOfflineDeVoices

  private fun applyLocaleVoice(engine: TextToSpeech, localeTag: String, preferredVoiceName: String? = null) {
    val locale = Locale.forLanguageTag(localeTag).takeIf { it.language.isNotBlank() } ?: Locale.GERMANY
    engine.language = locale

    val offlineMatching = engine.voices
      ?.filter { it.locale.language.equals(locale.language, ignoreCase = true) && !it.isNetworkConnectionRequired }
      ?.sortedByDescending { scoreOfflineVoice(it.name, it.quality, localeTag) }
      ?: emptyList()
    availableOfflineDeVoices = offlineMatching.map { it.name }

    val chosen = if (!preferredVoiceName.isNullOrBlank()) {
      offlineMatching.firstOrNull { it.name == preferredVoiceName } ?: offlineMatching.firstOrNull()
    } else {
      offlineMatching.firstOrNull()
    }
    if (chosen != null) {
      engine.voice = chosen
      selectedVoiceName = chosen.name
      selectedOffline = true
    } else {
      selectedVoiceName = engine.voice?.name ?: "default-$localeTag"
      selectedOffline = !(engine.voice?.isNetworkConnectionRequired ?: true)
    }
  }

  suspend fun setLanguage(localeTag: String): Boolean {
    val normalized = localeTag.trim().ifEmpty { "de-DE" }
    currentLocaleTag = normalized
    val engine = tts
    if (engine != null && readyDeferred?.isCompleted == true) {
      val ready = runCatching { readyDeferred!!.await() }.getOrDefault(false)
      if (ready) {
        applyLocaleVoice(engine, normalized)
        return true
      }
    }
    return true
  }

  suspend fun selectVoiceByName(voiceName: String): Boolean {
    if (!ensureReady()) return false
    val engine = tts ?: return false
    val match = engine.voices?.firstOrNull { it.name == voiceName } ?: return false
    engine.voice = match
    selectedVoiceName = match.name
    selectedOffline = !match.isNetworkConnectionRequired
    return true
  }

  private fun installDispatcherListener(engine: TextToSpeech) {
    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
      override fun onStart(id: String?) {
        if (id != null) utteranceMap[id]?.onStart?.invoke()
      }
      override fun onDone(id: String?) {
        if (id != null) utteranceMap.remove(id)?.onDone?.invoke()
      }
      @Deprecated("Deprecated in Android API")
      override fun onError(id: String?) {
        if (id != null) utteranceMap.remove(id)?.onError?.invoke()
      }
      override fun onError(id: String?, errorCode: Int) {
        if (id != null) utteranceMap.remove(id)?.onError?.invoke()
      }
    })
  }

  suspend fun ensureReady(preferredVoiceName: String? = null): Boolean {
    if (tts != null && readyDeferred?.isCompleted == true) {
      val ready = readyDeferred!!.await()
      if (ready && !preferredVoiceName.isNullOrBlank() && preferredVoiceName != selectedVoiceName) {
        selectVoiceByName(preferredVoiceName)
      }
      return ready
    }
    val def = CompletableDeferred<Boolean>()
    readyDeferred = def
    val newTts = TextToSpeech(context.applicationContext) { status ->
      if (status == TextToSpeech.SUCCESS) {
        val engine = tts
        if (engine != null) {
          installDispatcherListener(engine)
          applyLocaleVoice(engine, currentLocaleTag, preferredVoiceName)
          // Natural, warm timbre (no cartoonish chipmunk pitch)
          engine.setPitch(1.04f)
          engine.setSpeechRate(1.02f)
          def.complete(true)
        } else {
          def.complete(false)
        }
      } else {
        def.complete(false)
      }
    }
    tts = newTts
    return try {
      withTimeout(8_000L) { def.await() }
    } catch (_: TimeoutCancellationException) {
      // Prevent leaking TextToSpeech service connection on init timeout
      shutdown()
      false
    } catch (t: Throwable) {
      shutdown()
      throw t
    }
  }

  /** Speaks a short reply aloud using the offline voice (used until duck-audio-bridge:9446 is active). */
  suspend fun speakOffline(
    text: String,
    onStart: () -> Unit = {},
    onDone: () -> Unit = {},
  ): Boolean {
    val clean = text.trim()
    if (clean.isEmpty()) {
      onDone()
      return false
    }
    val ok = ensureReady()
    val engine = tts
    if (!ok || engine == null) {
      onDone()
      return false
    }
    val utteranceId = "speak_${UUID.randomUUID()}"
    utteranceMap[utteranceId] = UtteranceCallbacks(
      onStart = onStart,
      onDone = onDone,
      onError = onDone,
    )
    val params = Bundle().apply {
      putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
    }
    val rc = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
    if (rc != TextToSpeech.SUCCESS) {
      utteranceMap.remove(utteranceId)
      onDone()
      return false
    }
    return true
  }

  fun stopSpeaking() {
    try {
      tts?.stop()
    } catch (_: Exception) {
    }
  }

  suspend fun synthesizeOfflineWav(text: String): Pair<ByteArray?, TtsProbeResult> {
    val ok = ensureReady()
    val engine = tts
    if (!ok || engine == null) {
      return null to TtsProbeResult(false, selectedVoiceName, false, 0L, 0, "TTS-Engine nicht bereit.")
    }
    val tempFile = File(context.cacheDir, "tts_${UUID.randomUUID()}.wav")
    val utteranceId = "synth_${UUID.randomUUID()}"
    val done = CompletableDeferred<Boolean>()
    utteranceMap[utteranceId] = UtteranceCallbacks(
      onDone = { done.complete(true) },
      onError = { done.complete(false) },
    )

    val params = Bundle().apply {
      putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
    }
    val t0 = System.nanoTime()
    val rc = engine.synthesizeToFile(text, params, tempFile, utteranceId)
    if (rc != TextToSpeech.SUCCESS) {
      utteranceMap.remove(utteranceId)
      tempFile.delete()
      return null to TtsProbeResult(false, selectedVoiceName, selectedOffline, 0L, 0, "synthesizeToFile Fehler ($rc).")
    }
    return try {
      val completed = withTimeout(10_000L) { done.await() }
      val ms = (System.nanoTime() - t0) / 1_000_000L
      if (!completed || !tempFile.exists()) {
        null to TtsProbeResult(false, selectedVoiceName, selectedOffline, ms, 0, "Synthese fehlgeschlagen.")
      } else {
        val bytes = tempFile.readBytes()
        bytes to TtsProbeResult(
          ok = bytes.size > 44,
          voiceName = selectedVoiceName,
          offlineOnly = selectedOffline,
          synthesisMs = ms,
          wavBytes = bytes.size,
          detail = "Offline-WAV im RAM (${bytes.size} Bytes, $ms ms, Stimme: $selectedVoiceName)",
        )
      }
    } finally {
      utteranceMap.remove(utteranceId)
      // Strictly delete temporary audio immediately per AUFTRAG.md §5.3
      tempFile.delete()
    }
  }

  fun shutdown() {
    utteranceMap.clear()
    readyDeferred = null
    try { tts?.stop() } catch (_: Exception) {}
    try { tts?.shutdown() } catch (_: Exception) {}
    tts = null
  }
}

/**
 * On-device multi-language Speech-to-Text recognizer using Android's SpeechRecognizer.
 * Supports dynamic locale switching (`de-DE`, `en-US`, `fr-FR`, `es-ES`, `zh-CN`) and
 * prefers offline on-device recognition so the user can talk directly to the duck
 * without any cloud API key.
 */
class OfflineGermanStt(private val context: Context) {
  private val mainHandler = Handler(Looper.getMainLooper())
  private var recognizer: SpeechRecognizer? = null
  private var pipeReadFd: ParcelFileDescriptor? = null
  private var pipeWriteFd: ParcelFileDescriptor? = null
  private val pipeQueue = java.util.concurrent.ArrayBlockingQueue<ByteArray>(48)
  private val pipeRunning = java.util.concurrent.atomic.AtomicBoolean(false)
  private var pipeWriterThread: Thread? = null
  @Volatile private var currentLocaleTag: String = "de-DE"
  @Volatile var isListening: Boolean = false
    private set

  fun setLanguage(localeTag: String) {
    val clean = localeTag.trim()
    if (clean.isNotEmpty()) {
      currentLocaleTag = clean
    }
  }

  fun currentLanguageTag(): String = currentLocaleTag

  /**
   * Starts on-device High German (de-DE) SpeechRecognizer.
   * When `useExternalDuckMicPipe == true` (Android 13+ / API 33+), uses `createOnDeviceSpeechRecognizer`
   * with `EXTRA_AUDIO_SOURCE` fed via a NON-BLOCKING bounded queue so the duck audio socket NEVER stalls!
   */
  fun startListening(
    useExternalDuckMicPipe: Boolean = false,
    onReady: () -> Unit,
    onPartial: (String) -> Unit,
    onFinal: (String) -> Unit,
    onError: (String) -> Unit,
  ) {
    mainHandler.post {
      stopInternal()
      val useOnDevice = useExternalDuckMicPipe && Build.VERSION.SDK_INT >= 33 &&
        SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

      val sr = try {
        if (useOnDevice && Build.VERSION.SDK_INT >= 31) {
          SpeechRecognizer.createOnDeviceSpeechRecognizer(context.applicationContext)
        } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
          SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        } else {
          onError("Spracherkennung auf diesem Gerät nicht verfügbar.")
          return@post
        }
      } catch (e: Exception) {
        onError("Spracherkennung konnte nicht gestartet werden: ${e.message}")
        return@post
      }
      recognizer = sr
      isListening = true

      sr.setRecognitionListener(object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = onReady()
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
          isListening = false
        }
        override fun onPartialResults(partialResults: Bundle?) {
          val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
          if (!text.isNullOrEmpty()) onPartial(text)
        }
        override fun onResults(results: Bundle?) {
          isListening = false
          val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
          destroyRecognizer()
          if (text.isNotEmpty()) {
            onFinal(text)
          } else {
            onError("Ich habe leider nichts verstanden – probier es noch einmal!")
          }
        }
        override fun onError(error: Int) {
          isListening = false
          destroyRecognizer()
          val msg = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
              "Keine Sprache erkannt – sprich etwas näher zur Ente oder probier es noch einmal."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
              "Mikrofon-Berechtigung fehlt."
            SpeechRecognizer.ERROR_AUDIO ->
              "Mikrofon-Aufnahmefehler (Code 3)."
            else -> "Spracherkennung beendet (Code $error)."
          }
          onError(msg)
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
      })

      val localeTag = currentLocaleTag
      val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
        putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        if (useOnDevice && Build.VERSION.SDK_INT >= 33) {
          val pipe = ParcelFileDescriptor.createPipe()
          pipeReadFd = pipe[0]
          pipeWriteFd = pipe[1]
          pipeQueue.clear()
          pipeRunning.set(true)
          val writeOut = FileOutputStream(pipe[1].fileDescriptor)
          pipeWriterThread = Thread({
            try {
              while (pipeRunning.get()) {
                val chunk = pipeQueue.poll(150, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                writeOut.write(chunk)
              }
            } catch (_: Exception) {
            } finally {
              try { writeOut.close() } catch (_: Exception) {}
            }
          }, "duck-mic-stt-pipe").apply {
            isDaemon = true
            start()
          }
          putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
          putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
          putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
          putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
        }
      }
      try {
        sr.startListening(intent)
      } catch (e: Exception) {
        isListening = false
        destroyRecognizer()
        onError("Konnte Zuhören nicht starten: ${e.message}")
      }
    }
  }

  /** Non-blocking feed of 16 kHz mono S16_LE PCM bytes from the duck's microphone (never blocks reader socket!). */
  fun feedDuckMicPcm16k(pcm16k: ByteArray) {
    if (!pipeRunning.get()) return
    while (!pipeQueue.offer(pcm16k)) {
      pipeQueue.poll() // drop oldest 20 ms chunk if STT lags
    }
  }

  fun stopListening() {
    mainHandler.post { stopInternal() }
  }

  private fun stopInternal() {
    isListening = false
    closePipe()
    try {
      recognizer?.stopListening()
    } catch (_: Exception) {
    }
    destroyRecognizer()
  }

  private fun closePipe() {
    pipeRunning.set(false)
    pipeQueue.clear()
    try { pipeWriteFd?.close() } catch (_: Exception) {}
    try { pipeReadFd?.close() } catch (_: Exception) {}
    pipeWriteFd = null
    pipeReadFd = null
    pipeWriterThread = null
  }

  private fun destroyRecognizer() {
    closePipe()
    try {
      recognizer?.cancel()
      recognizer?.destroy()
    } catch (_: Exception) {
    }
    recognizer = null
  }
}

enum class LocalModelBackend(val labelDe: String) {
  GEMMA4_OFFLINE_TTS("Gemma 4 (.litertlm) + Offline-Stimme (de-DE)"),
  LFM3_OMNI_2B("LFM3-Omni-2B (LiteRT CompiledModel, native Sprache)"),
  DETERMINISTIC_FALLBACK("Deterministischer Offline-Kern (ohne großes LLM)"),
}

data class SelectedLocalModel(
  val backend: LocalModelBackend = LocalModelBackend.GEMMA4_OFFLINE_TTS,
  val displayName: String = "Noch keine Modelldatei importiert (SAF wählen)",
  val uriString: String? = null,
  val sizeBytes: Long = 0L,
)
