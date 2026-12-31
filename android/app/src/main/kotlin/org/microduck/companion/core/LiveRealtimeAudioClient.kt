package org.microduck.companion.core

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class LiveProvider(val labelDe: String, val defaultModel: String, val inputSampleRateHz: Int) {
  GEMINI_LIVE("Gemini Live 1 (v1beta)", "gemini-live-1", 16_000),
  OPENAI_REALTIME("OpenAI Realtime (gpt-realtime-2.1-mini)", "gpt-realtime-2.1-mini", 24_000),
}

data class LiveToolCall(
  val id: String,
  val name: String,
  val args: JSONObject = JSONObject(),
)

data class LiveServerEvent(
  val ready: Boolean = false,
  val interrupted: Boolean = false,
  val turnComplete: Boolean = false,
  val pcm24k: ByteArray? = null,
  val userTranscriptDelta: String? = null,
  val modelTranscriptDelta: String? = null,
  val toolCalls: List<LiveToolCall> = emptyList(),
  val errorMessage: String? = null,
)

/**
 * Pure, unit-testable JSON wire framing for Google Gemini Live 1 (BidiGenerateContent v1beta)
 * and OpenAI Realtime API (gpt-realtime-2.1 / gpt-realtime-2.1-mini) with native robot tool calling.
 */
object LiveProtocolCodec {
  const val GEMINI_WS_URL =
    "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

  fun openAiWsUrl(model: String): String =
    "wss://api.openai.com/v1/realtime?model=${model.trim().ifEmpty { "gpt-realtime-2.1-mini" }}"

  private fun buildRobotFunctionDeclarations(forOpenAi: Boolean): JSONArray {
    fun fn(name: String, desc: String, props: JSONObject, required: List<String> = emptyList()): JSONObject {
      val params = JSONObject()
        .put("type", "object")
        .put("properties", props)
      if (required.isNotEmpty()) params.put("required", JSONArray(required))
      return JSONObject().apply {
        if (forOpenAi) put("type", "function")
        put("name", name)
        put("description", desc)
        put("parameters", params)
      }
    }

    return JSONArray()
      .put(
        fn(
          name = "duck_move",
          desc = "Bewegt die echte Microduck-Ente: vorwärts gehen, rückwärts gehen oder nach links/rechts/um drehen. Immer aufrufen, wenn der Mensch die Ente bittet sich zu bewegen, zu laufen oder sich zu drehen.",
          props = JSONObject()
            .put(
              "direction",
              JSONObject()
                .put("type", "string")
                .put("enum", JSONArray(listOf("forward", "backward", "left", "right", "turn_around")))
                .put("description", "Bewegungsrichtung der Ente"),
            )
            .put(
              "steps",
              JSONObject()
                .put("type", "integer")
                .put("description", "Anzahl Schritte / Intensität von 1 (kurz) bis 4 (länger), Standard 2"),
            ),
          required = listOf("direction"),
        ),
      )
      .put(
        fn(
          name = "duck_posture",
          desc = "Lässt die Ente wirklich aufstehen (stand) oder sich hinsetzen (sit).",
          props = JSONObject().put(
            "action",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("stand", "sit")))
              .put("description", "Gewünschte Haltung"),
          ),
          required = listOf("action"),
        ),
      )
      .put(
        fn(
          name = "duck_head",
          desc = "Bewegt den Kopf der Ente: Mensch anschauen (look_at_user), links/rechts/hoch/runter/mitte schauen, nicken (nod), Kopf schütteln (shake_no) oder neugierig schief legen (tilt).",
          props = JSONObject().put(
            "action",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("look_at_user", "left", "right", "up", "down", "center", "nod", "shake_no", "tilt"))),
          ),
          required = listOf("action"),
        ),
      )
      .put(
        fn(
          name = "duck_sound",
          desc = "Spielt einen echten Entenlaut (quack, happy, curious) mit Schnabelbewegung.",
          props = JSONObject().put(
            "sound",
            JSONObject()
              .put("type", "string")
              .put("enum", JSONArray(listOf("quack", "happy", "curious"))),
          ),
          required = listOf("sound"),
        ),
      )
      .put(
        fn(
          name = "duck_flashlight",
          desc = "Schaltet das Gesichtslicht / die Taschenlampe der Ente ein oder aus.",
          props = JSONObject().put("on", JSONObject().put("type", "boolean")),
          required = listOf("on"),
        ),
      )
      .put(
        fn(
          name = "duck_search_and_go",
          desc = "Sucht mit der Kamera nach einem Gegenstand oder einer Person (z. B. Christbaum, Häferl, Ball, Person) und geht bei walk_to_target=true vorsichtig dorthin.",
          props = JSONObject()
            .put("target", JSONObject().put("type", "string").put("description", "Name des Ziels oder 'Person' für Komm her"))
            .put("walk_to_target", JSONObject().put("type", "boolean").put("description", "true um hinzugehen, false um nur zu suchen")),
          required = listOf("target"),
        ),
      )
      .put(
        fn(
          name = "duck_recognize_person",
          desc = "Startet die lokale SFace-128D-Gesichtserkennung über die Kamera der Ente und liefert den Namen der erkannten bekannten Person zurück. Immer aufrufen, wenn jemand fragt 'Erkennst du mich?' oder 'Wer bin ich?'.",
          props = JSONObject(),
        ),
      )
      .put(
        fn(
          name = "duck_stop",
          desc = "Stoppt sofort alle Bewegungen und Spielmodi der Ente.",
          props = JSONObject(),
        ),
      )
  }

  fun buildGeminiSetup(model: String, systemPrompt: String, voiceName: String = "Fola"): String {
    // BidiGenerateContent only supports gemini-live-1 / gemini-4-live (NOT gemini-live-duplex-1!)
    val safeModel = if (model.contains("duplex", ignoreCase = true) || model.isBlank()) {
      "gemini-live-1"
    } else {
      model.trim()
    }
    val cleanModel = if (safeModel.startsWith("models/")) safeModel else "models/$safeModel"
    return JSONObject().put(
      "setup",
      JSONObject().apply {
        put("model", cleanModel)
        put(
          "generationConfig",
          JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            put(
              "speechConfig",
              JSONObject().put(
                "voiceConfig",
                JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName)),
              ),
            )
          },
        )
        put(
          "systemInstruction",
          JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
        )
        put(
          "tools",
          JSONArray().put(
            JSONObject().put("functionDeclarations", buildRobotFunctionDeclarations(forOpenAi = false)),
          ),
        )
        // Sliding window compression prevents hard 2-minute disconnects when live camera video is streaming!
        put(
          "contextWindowCompression",
          JSONObject().put("slidingWindow", JSONObject()),
        )
        put("inputAudioTranscription", JSONObject())
        put("outputAudioTranscription", JSONObject())
        // Calm, noise-resistant VAD so room noise & echoes don't cause false barge-in or phantom words
        put(
          "realtimeInputConfig",
          JSONObject().put(
            "automaticActivityDetection",
            JSONObject()
              .put("disabled", false)
              .put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
              .put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
              .put("prefixPaddingMs", 250)
              .put("silenceDurationMs", 700),
          ),
        )
      },
    ).toString()
  }

  fun buildGeminiToolResponse(callId: String, name: String, resultText: String, ok: Boolean = true): String =
    JSONObject().put(
      "toolResponse",
      JSONObject().put(
        "functionResponses",
        JSONArray().put(
          JSONObject()
            .put("id", callId)
            .put("name", name)
            .put(
              "response",
              JSONObject()
                .put("ok", ok)
                .put("result", resultText),
            ),
        ),
      ),
    ).toString()

  fun buildGeminiAudioChunk(pcm16kBase64: String): String =
    JSONObject().put(
      "realtimeInput",
      JSONObject().put(
        "audio",
        JSONObject()
          .put("mimeType", "audio/pcm;rate=16000")
          .put("data", pcm16kBase64),
      ),
    ).toString()

  fun buildGeminiVideoFrame(jpegBase64: String): String =
    JSONObject().put(
      "realtimeInput",
      JSONObject().put(
        "video",
        JSONObject()
          .put("mimeType", "image/jpeg")
          .put("data", jpegBase64),
      ),
    ).toString()

  fun buildGeminiTextTurn(text: String): String =
    JSONObject().put(
      "clientContent",
      JSONObject()
        .put(
          "turns",
          JSONArray().put(
            JSONObject()
              .put("role", "user")
              .put("parts", JSONArray().put(JSONObject().put("text", text))),
          ),
        )
        .put("turnComplete", true),
    ).toString()

  fun buildOpenAiSessionUpdate(systemPrompt: String, voice: String = "alloy"): String =
    JSONObject().apply {
      put("type", "session.update")
      put(
        "session",
        JSONObject().apply {
          put("modalities", JSONArray().put("text").put("audio"))
          put("instructions", systemPrompt)
          put("voice", voice)
          put("input_audio_format", "pcm16")
          put("output_audio_format", "pcm16")
          put("input_audio_transcription", JSONObject().put("model", "whisper-1"))
          put("tools", buildRobotFunctionDeclarations(forOpenAi = true))
          put("tool_choice", "auto")
          put(
            "turn_detection",
            JSONObject()
              .put("type", "server_vad")
              .put("threshold", 0.72)
              .put("prefix_padding_ms", 350)
              .put("silence_duration_ms", 700),
          )
        },
      )
    }.toString()

  fun buildOpenAiToolOutputItem(callId: String, resultText: String, ok: Boolean = true): String =
    JSONObject()
      .put("type", "conversation.item.create")
      .put(
        "item",
        JSONObject()
          .put("type", "function_call_output")
          .put("call_id", callId)
          .put("output", JSONObject().put("ok", ok).put("result", resultText).toString()),
      )
      .toString()

  fun buildOpenAiAudioChunk(pcm24kBase64: String): String =
    JSONObject()
      .put("type", "input_audio_buffer.append")
      .put("audio", pcm24kBase64)
      .toString()

  fun buildOpenAiTextItem(text: String): String =
    JSONObject()
      .put("type", "conversation.item.create")
      .put(
        "item",
        JSONObject()
          .put("type", "message")
          .put("role", "user")
          .put(
            "content",
            JSONArray().put(JSONObject().put("type", "input_text").put("text", text)),
          ),
      )
      .toString()

  fun buildOpenAiResponseCreate(): String = JSONObject().put("type", "response.create").toString()

  fun parseServerJson(
    provider: LiveProvider,
    rawJson: String,
    decodeBase64: (String) -> ByteArray = { Base64.decode(it, Base64.DEFAULT) },
  ): LiveServerEvent {
    val obj = JSONObject(rawJson)
    return when (provider) {
      LiveProvider.GEMINI_LIVE -> {
        if (obj.has("setupComplete")) {
          return LiveServerEvent(ready = true)
        }
        val err = obj.optJSONObject("error")
        if (err != null) {
          return LiveServerEvent(errorMessage = err.optString("message", "Gemini Live Fehler"))
        }
        val tcObj = obj.optJSONObject("toolCall")
        if (tcObj != null) {
          val fcArr = tcObj.optJSONArray("functionCalls")
          val calls = mutableListOf<LiveToolCall>()
          if (fcArr != null) {
            for (i in 0 until fcArr.length()) {
              val fc = fcArr.optJSONObject(i) ?: continue
              val id = fc.optString("id").ifBlank { "call-$i" }
              val name = fc.optString("name").trim()
              if (name.isNotEmpty()) {
                calls += LiveToolCall(id = id, name = name, args = fc.optJSONObject("args") ?: JSONObject())
              }
            }
          }
          if (calls.isNotEmpty()) return LiveServerEvent(toolCalls = calls)
        }
        val sc = obj.optJSONObject("serverContent") ?: return LiveServerEvent()
        val interrupted = sc.optBoolean("interrupted", false)
        val turnComplete = sc.optBoolean("turnComplete", false)
        val userT = sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
        val modelT = sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }
        var audioBytes: ByteArray? = null
        val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
        if (parts != null) {
          for (i in 0 until parts.length()) {
            val inline = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
            val mime = inline.optString("mimeType", "")
            if (mime.startsWith("audio/pcm")) {
              val b = decodeBase64(inline.getString("data"))
              // Ignore tiny leading zero-byte marker packets (<= 4 bytes)
              if (b.size > 4) {
                audioBytes = if (audioBytes == null) b else audioBytes + b
              }
            }
          }
        }
        LiveServerEvent(
          interrupted = interrupted,
          turnComplete = turnComplete,
          pcm24k = audioBytes,
          userTranscriptDelta = userT,
          modelTranscriptDelta = modelT,
        )
      }

      LiveProvider.OPENAI_REALTIME -> {
        when (obj.optString("type")) {
          "session.created", "session.updated" -> LiveServerEvent(ready = true)
          "input_audio_buffer.speech_started" -> LiveServerEvent(interrupted = true)
          "response.done", "response.audio.done", "response.output_audio.done" -> LiveServerEvent(turnComplete = true)
          "response.audio.delta", "response.output_audio.delta" -> {
            val delta = obj.optString("delta", "")
            val b = if (delta.isNotEmpty()) decodeBase64(delta) else null
            LiveServerEvent(pcm24k = b)
          }
          "response.audio_transcript.delta", "response.output_audio_transcript.delta" ->
            LiveServerEvent(modelTranscriptDelta = obj.optString("delta").takeIf { it.isNotEmpty() })
          "conversation.item.input_audio_transcription.completed" ->
            LiveServerEvent(userTranscriptDelta = obj.optString("transcript").takeIf { it.isNotEmpty() })
          "response.function_call_arguments.done" -> {
            val callId = obj.optString("call_id").ifBlank { obj.optString("item_id", "oai-call") }
            val name = obj.optString("name").trim()
            val args = try {
              JSONObject(obj.optString("arguments", "{}"))
            } catch (_: Exception) {
              JSONObject()
            }
            if (name.isNotEmpty()) {
              LiveServerEvent(toolCalls = listOf(LiveToolCall(callId, name, args)))
            } else {
              LiveServerEvent()
            }
          }
          "error" -> {
            val msg = obj.optJSONObject("error")?.optString("message") ?: "OpenAI Realtime Fehler"
            LiveServerEvent(errorMessage = msg)
          }
          else -> LiveServerEvent()
        }
      }
    }
  }
}

/**
 * Abstract audio I/O boundary so the Live Realtime client can switch from
 * phone host diagnostic audio to the Microduck's own mic/speaker without touching protocol logic.
 */
interface LiveAudioIo {
  fun startCapture(sampleRateHz: Int, onPcmChunk: (ByteArray) -> Unit)
  fun playPcm24k(pcmBytes: ByteArray)
  fun flushPlayback()
  fun endSpeakerTurn() {}
  fun stop()
}

/**
 * Host diagnostic audio I/O on Pixel (AudioRecord with AcousticEchoCanceler + 24 kHz AudioTrack).
 * Only instantiated after explicit user opt-in and runtime RECORD_AUDIO grant.
 */
class HostPhoneDiagnosticAudioIo : LiveAudioIo {
  private val running = AtomicBoolean(false)
  private var recordThread: Thread? = null
  private var recorder: AudioRecord? = null
  private var aec: AcousticEchoCanceler? = null
  private var track: AudioTrack? = null
  private val trackLock = Any()

  private fun ensureTrack(): AudioTrack {
    synchronized(trackLock) {
      track?.let { return it }
      val minBuf = AudioTrack.getMinBufferSize(
        24_000,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      ).coerceAtLeast(4800)
      val at = AudioTrack.Builder()
        .setAudioAttributes(
          AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
        )
        .setAudioFormat(
          AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(24_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build(),
        )
        .setBufferSizeInBytes(minBuf * 2)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
      at.play()
      track = at
      return at
    }
  }

  @SuppressLint("MissingPermission")
  override fun startCapture(sampleRateHz: Int, onPcmChunk: (ByteArray) -> Unit) {
    if (!running.compareAndSet(false, true)) return
    val minBuf = AudioRecord.getMinBufferSize(
      sampleRateHz,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    ).coerceAtLeast(sampleRateHz / 5)
    val rec = AudioRecord(
      MediaRecorder.AudioSource.VOICE_COMMUNICATION,
      sampleRateHz,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      minBuf * 2,
    )
    if (rec.state != AudioRecord.STATE_INITIALIZED) {
      running.set(false)
      rec.release()
      throw IllegalStateException("Mikrofon konnte nicht initialisiert werden.")
    }
    if (AcousticEchoCanceler.isAvailable()) {
      aec = AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true }
    }
    recorder = rec
    rec.startRecording()
    val frameBytes = (sampleRateHz / 10) * 2 // 100 ms chunks
    recordThread = Thread({
      val buf = ByteArray(frameBytes)
      while (running.get()) {
        val n = rec.read(buf, 0, buf.size)
        if (n > 0) {
          onPcmChunk(buf.copyOf(n))
        }
      }
    }, "microduck-live-mic").apply { start() }
  }

  override fun playPcm24k(pcmBytes: ByteArray) {
    if (pcmBytes.isEmpty()) return
    try {
      ensureTrack().write(pcmBytes, 0, pcmBytes.size)
    } catch (_: Throwable) {
    }
  }

  override fun flushPlayback() {
    synchronized(trackLock) {
      try {
        track?.pause()
        track?.flush()
        track?.play()
      } catch (_: Throwable) {
      }
    }
  }

  override fun stop() {
    running.set(false)
    try {
      recorder?.stop()
    } catch (_: Throwable) {
    }
    try {
      recordThread?.join(400)
    } catch (_: Throwable) {
    }
    try {
      aec?.release()
      recorder?.release()
    } catch (_: Throwable) {
    }
    synchronized(trackLock) {
      try {
        track?.stop()
        track?.release()
      } catch (_: Throwable) {
      }
      track = null
    }
    aec = null
    recorder = null
    recordThread = null
  }
}

/**
 * Hybrid audio I/O allowing independent user selection of:
 *  - Microphone: Duck Mic (`9446`) OR Phone Mic
 *  - Speaker: Duck Speaker (`9446`) OR Phone Speaker
 * Works identically for both Gemini Live 1 and OpenAI Realtime!
 */
class HybridLiveAudioIo(
  private val phoneIo: HostPhoneDiagnosticAudioIo = HostPhoneDiagnosticAudioIo(),
  private val duckAudio: DuckNoiseAudioClient,
  private val useDuckMic: () -> Boolean,
  private val useDuckSpeaker: () -> Boolean,
  private val onBeakOpen: (Float) -> Unit,
) : LiveAudioIo {
  private var duckMicActive = false
  @Volatile private var lastDuckSpeakerAudioMs = 0L
  private val beakCloseHandler = android.os.Handler(android.os.Looper.getMainLooper())
  private val beakCloseRunnable = Runnable { onBeakOpen(0f) }

  private fun pulseBeakWithAutoClose(open: Float) {
    beakCloseHandler.removeCallbacks(beakCloseRunnable)
    onBeakOpen(open.coerceIn(0f, 1f))
    if (open > 0.02f) {
      beakCloseHandler.postDelayed(beakCloseRunnable, 220L)
    }
  }

  override fun startCapture(sampleRateHz: Int, onPcmChunk: (ByteArray) -> Unit) {
    if (useDuckMic() && duckAudio.isConnected) {
      duckMicActive = true
      duckAudio.startMicCaptureForRate(sampleRateHz) { pcm ->
        // Half-duplex echo guard when BOTH duck mic and duck speaker are active on the robot
        if (useDuckSpeaker() && (System.currentTimeMillis() - lastDuckSpeakerAudioMs) < 850L) {
          onPcmChunk(ByteArray(pcm.size)) // send clean silence so VAD doesn't cut off duck's own voice
          return@startMicCaptureForRate
        }
        onPcmChunk(pcm)
      }
    } else {
      duckMicActive = false
      phoneIo.startCapture(sampleRateHz) { pcm ->
        // Gentle phone-mic echo guard & noise floor suppression
        if (useDuckSpeaker() && (System.currentTimeMillis() - lastDuckSpeakerAudioMs) < 750L) {
          onPcmChunk(ByteArray(pcm.size))
          return@startCapture
        }
        val rms = DuckNoiseAudioClient.computeRmsNormalized(pcm)
        if (rms < 0.012f) {
          onPcmChunk(ByteArray(pcm.size))
        } else {
          onPcmChunk(pcm)
        }
      }
    }
  }

  override fun playPcm24k(pcmBytes: ByteArray) {
    if (pcmBytes.isEmpty()) return
    if (useDuckSpeaker() && duckAudio.isConnected) {
      lastDuckSpeakerAudioMs = System.currentTimeMillis()
      val ok = duckAudio.streamPcm24kChunk(pcmBytes) { open -> pulseBeakWithAutoClose(open) }
      if (ok) return
    }
    val rms = DuckNoiseAudioClient.computeRmsNormalized(pcmBytes)
    val open = if (rms < 0.015f) 0f else kotlin.math.min(1.0f, (rms * 6.5f).coerceIn(0.22f, 1.0f))
    pulseBeakWithAutoClose(open)
    phoneIo.playPcm24k(pcmBytes)
  }

  override fun endSpeakerTurn() {
    beakCloseHandler.removeCallbacks(beakCloseRunnable)
    duckAudio.endSpeakerStream()
    onBeakOpen(0f)
  }

  override fun flushPlayback() {
    beakCloseHandler.removeCallbacks(beakCloseRunnable)
    if (duckAudio.isConnected) duckAudio.flushSpeaker()
    phoneIo.flushPlayback()
    onBeakOpen(0f)
  }

  override fun stop() {
    beakCloseHandler.removeCallbacks(beakCloseRunnable)
    if (duckMicActive) {
      duckAudio.stopMicCapture()
      duckMicActive = false
    }
    if (duckAudio.isConnected) duckAudio.endSpeakerStream()
    phoneIo.stop()
    onBeakOpen(0f)
  }
}

interface LiveSessionListener {
  fun onStatus(status: String, connected: Boolean)
  fun onUserTranscript(delta: String)
  fun onModelTranscript(delta: String)
  fun onToolCall(call: LiveToolCall) {}
  fun onBargeIn()
  fun onError(message: String)
}

/**
 * Bidirectional Cloud Live Realtime Audio Client (Gemini Live 1 & OpenAI Realtime).
 * Uses OkHttp WebSockets + HostPhoneDiagnosticAudioIo (swappable to Duck audio bridge later).
 */
class LiveRealtimeAudioClient(
  private val audioIo: LiveAudioIo = HostPhoneDiagnosticAudioIo(),
) {
  private val http = OkHttpClient.Builder()
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .build()

  @Volatile private var ws: WebSocket? = null
  @Volatile private var currentProvider: LiveProvider? = null
  private val active = AtomicBoolean(false)
  private val setupReady = AtomicBoolean(false)
  private var micStreaming = false

  fun isActive(): Boolean = active.get()
  fun isReady(): Boolean = active.get() && setupReady.get()

  fun connect(
    provider: LiveProvider,
    modelName: String,
    apiKey: String,
    systemPrompt: String,
    enableMic: Boolean,
    listener: LiveSessionListener,
  ) {
    disconnect()
    if (apiKey.isBlank()) {
      listener.onError("Kein API-Key für ${provider.labelDe} gespeichert.")
      return
    }
    currentProvider = provider
    micStreaming = enableMic
    active.set(true)
    listener.onStatus("Verbinde mit ${provider.labelDe} ($modelName)…", false)

    val reqBuilder = when (provider) {
      LiveProvider.GEMINI_LIVE -> Request.Builder()
        .url(LiveProtocolCodec.GEMINI_WS_URL)
        .header("x-goog-api-key", apiKey)
      LiveProvider.OPENAI_REALTIME -> Request.Builder()
        .url(LiveProtocolCodec.openAiWsUrl(modelName))
        .header("Authorization", "Bearer $apiKey")
        .header("OpenAI-Beta", "realtime=v1")
    }

    ws = http.newWebSocket(reqBuilder.build(), object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        if (ws !== webSocket) return
        val setupJson = when (provider) {
          LiveProvider.GEMINI_LIVE -> LiveProtocolCodec.buildGeminiSetup(modelName, systemPrompt)
          LiveProvider.OPENAI_REALTIME -> LiveProtocolCodec.buildOpenAiSessionUpdate(systemPrompt)
        }
        webSocket.send(setupJson)
        if (provider == LiveProvider.OPENAI_REALTIME) {
          startMicIfRequested(provider, webSocket, listener)
        }
      }

      // CRITICAL: Gemini BidiGenerateContent sends JSON events inside BINARY WebSocket frames!
      override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
        if (ws !== webSocket) return
        onMessage(webSocket, bytes.utf8())
      }

      override fun onMessage(webSocket: WebSocket, text: String) {
        if (ws !== webSocket) return
        val ev = try {
          LiveProtocolCodec.parseServerJson(provider, text)
        } catch (_: Exception) {
          return
        }
        if (ev.ready) {
          setupReady.set(true)
          listener.onStatus("Live aktiv · ${provider.labelDe} ($modelName)", true)
          startMicIfRequested(provider, webSocket, listener)
        }
        if (ev.interrupted) {
          audioIo.endSpeakerTurn()
          audioIo.flushPlayback()
          listener.onBargeIn()
        }
        ev.pcm24k?.let { audioIo.playPcm24k(it) }
        if (ev.turnComplete) {
          audioIo.endSpeakerTurn()
        }
        ev.toolCalls.forEach { call -> listener.onToolCall(call) }
        ev.userTranscriptDelta?.let { listener.onUserTranscript(it) }
        ev.modelTranscriptDelta?.let { listener.onModelTranscript(it) }
        ev.errorMessage?.let { listener.onError(it) }
      }

      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (ws !== webSocket) return
        val code = response?.code?.let { " (HTTP $it)" } ?: ""
        val body = try { response?.body?.string()?.take(180) } catch (_: Exception) { null }
        val extra = if (!body.isNullOrBlank()) " · $body" else ""
        active.set(false)
        audioIo.stop()
        listener.onError("Live-Verbindung getrennt$code: ${t.message ?: "Netzwerkfehler"}$extra")
        listener.onStatus("Getrennt", false)
      }

      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        if (ws !== webSocket) return
        active.set(false)
        audioIo.stop()
        val detail = if (reason.isNotBlank()) "Beendet ($code): $reason" else "Beendet ($code)"
        if (code != 1000) listener.onError(detail)
        listener.onStatus(detail, false)
      }
    })
  }

  private fun startMicIfRequested(provider: LiveProvider, webSocket: WebSocket, listener: LiveSessionListener) {
    if (!micStreaming || !active.get()) return
    try {
      audioIo.startCapture(provider.inputSampleRateHz) { pcm ->
        if (!active.get()) return@startCapture
        val b64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
        val frame = when (provider) {
          LiveProvider.GEMINI_LIVE -> LiveProtocolCodec.buildGeminiAudioChunk(b64)
          LiveProvider.OPENAI_REALTIME -> LiveProtocolCodec.buildOpenAiAudioChunk(b64)
        }
        webSocket.send(frame)
      }
    } catch (t: Throwable) {
      listener.onError("Mikrofon-Start fehlgeschlagen: ${t.message}")
    }
  }

  fun sendVideoFrameJpeg(jpegBytes: ByteArray): Boolean {
    val webSocket = ws ?: return false
    if (!active.get() || !setupReady.get() || currentProvider != LiveProvider.GEMINI_LIVE || jpegBytes.isEmpty()) return false
    val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
    return webSocket.send(LiveProtocolCodec.buildGeminiVideoFrame(b64))
  }

  fun sendToolResponse(callId: String, name: String, resultText: String, ok: Boolean = true) {
    val webSocket = ws ?: return
    val provider = currentProvider ?: return
    if (!active.get()) return
    when (provider) {
      LiveProvider.GEMINI_LIVE -> {
        webSocket.send(LiveProtocolCodec.buildGeminiToolResponse(callId, name, resultText, ok))
      }
      LiveProvider.OPENAI_REALTIME -> {
        webSocket.send(LiveProtocolCodec.buildOpenAiToolOutputItem(callId, resultText, ok))
        webSocket.send(LiveProtocolCodec.buildOpenAiResponseCreate())
      }
    }
  }

  fun sendTextTurn(text: String) {
    val webSocket = ws ?: return
    val provider = currentProvider ?: return
    if (!active.get() || !setupReady.get() || text.isBlank()) return
    when (provider) {
      LiveProvider.GEMINI_LIVE -> webSocket.send(LiveProtocolCodec.buildGeminiTextTurn(text))
      LiveProvider.OPENAI_REALTIME -> {
        webSocket.send(LiveProtocolCodec.buildOpenAiTextItem(text))
        webSocket.send(LiveProtocolCodec.buildOpenAiResponseCreate())
      }
    }
  }

  fun disconnect() {
    active.set(false)
    setupReady.set(false)
    audioIo.endSpeakerTurn()
    audioIo.stop()
    try {
      ws?.close(1000, "user_stop")
    } catch (_: Throwable) {
    }
    ws = null
    currentProvider = null
  }
}
