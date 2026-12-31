package org.microduck.companion.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Authenticated, audio-only LAN client for `duck-audio-bridge` on port `9446`.
 *
 * Uses the EXACT same `Noise_NNpsk0_25519_ChaChaPoly_SHA256` credential (`md1:<robot_id>:<64hex>`)
 * already stored in Android Keystore for `duck-gateway` (`9443`/`9444`).
 * Transports ONLY framed 48 kHz mono S16_LE PCM audio (mic capture + speaker playback) —
 * zero shell, zero file access, zero motor RPCs.
 */
class DuckNoiseAudioClient {
  companion object {
    const val MSG_CAPTURE_START: Byte = 0x01
    const val MSG_CAPTURE_PCM: Byte = 0x02
    const val MSG_CAPTURE_STOP: Byte = 0x03
    const val MSG_PLAY_START: Byte = 0x11
    const val MSG_PLAY_PCM: Byte = 0x12
    const val MSG_PLAY_FLUSH: Byte = 0x13
    const val MSG_PLAY_STOP: Byte = 0x14
    const val MSG_STATUS: Byte = 0x20
    const val MSG_PING: Byte = 0x30
    const val MSG_PONG: Byte = 0x31

    const val DUCK_PCM_RATE = 48_000
    const val STT_PCM_RATE = 16_000
    const val CHUNK_BYTES_48K = 1920 // 20 ms @ 48 kHz mono S16_LE

    /** Extracts (sampleRate, rawS16LeMonoPcm) from a standard PCM WAV byte array. */
    fun parseWavPcm(wav: ByteArray): Pair<Int, ByteArray> {
      if (wav.size < 44) return DUCK_PCM_RATE to ByteArray(0)
      val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
      val channels = bb.getShort(22).toInt().coerceAtLeast(1)
      val rate = bb.getInt(24).coerceIn(8_000, 96_000)
      // Locate 'data' chunk robustly using Long offsets to prevent Int overflow on crafted WAVs
      var pos = 12L
      val wavLen = wav.size.toLong()
      while (pos + 8L <= wavLen) {
        val posInt = pos.toInt()
        val tag = String(wav, posInt, 4, Charsets.US_ASCII)
        val chunkSize = bb.getInt(posInt + 4).toLong() and 0xFFFF_FFFFL
        pos += 8L
        if (tag == "data") {
          val end = minOf(wavLen, pos + chunkSize).toInt()
          val start = pos.toInt()
          if (start >= end) return rate to ByteArray(0)
          val raw = wav.copyOfRange(start, end)
          return if (channels == 1) rate to raw else rate to downmixToMono(raw, channels)
        }
        val padded = chunkSize + (chunkSize and 1L)
        if (padded > wavLen - pos) break
        pos += padded
      }
      return rate to wav.copyOfRange(44, wav.size)
    }

    private fun downmixToMono(pcm: ByteArray, channels: Int): ByteArray {
      val frames = pcm.size / (2 * channels)
      val out = ByteArray(frames * 2)
      for (f in 0 until frames) {
        var sum = 0
        for (c in 0 until channels) {
          val idx = (f * channels + c) * 2
          val lo = pcm[idx].toInt() and 0xFF
          val hi = pcm[idx + 1].toInt()
          sum += (hi shl 8) or lo
        }
        val avg = (sum / channels).coerceIn(-32768, 32767)
        out[f * 2] = (avg and 0xFF).toByte()
        out[f * 2 + 1] = ((avg shr 8) and 0xFF).toByte()
      }
      return out
    }

    /** Linear resampler for mono S16_LE PCM (e.g. 24 kHz TTS -> 48 kHz duck speaker, or 48 kHz -> 16 kHz STT). */
    fun resampleS16LeMono(pcm: ByteArray, srcRate: Int, dstRate: Int): ByteArray {
      if (srcRate == dstRate || pcm.size < 4) return pcm
      val srcSamples = pcm.size / 2
      val ratio = srcRate.toDouble() / dstRate.toDouble()
      val dstSamples = (srcSamples / ratio).toInt().coerceAtLeast(1)
      val out = ByteArray(dstSamples * 2)
      val maxIdx = srcSamples - 1
      for (i in 0 until dstSamples) {
        val pos = i * ratio
        val idx = pos.toInt().coerceAtMost(maxIdx)
        val next = min(idx + 1, maxIdx)
        val frac = pos - idx
        val s0 = ((pcm[idx * 2 + 1].toInt() shl 8) or (pcm[idx * 2].toInt() and 0xFF))
        val s1 = ((pcm[next * 2 + 1].toInt() shl 8) or (pcm[next * 2].toInt() and 0xFF))
        val v = (s0 + (s1 - s0) * frac).toInt().coerceIn(-32768, 32767)
        out[i * 2] = (v and 0xFF).toByte()
        out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
      }
      return out
    }

    /** Fast 3:1 box-filter decimation from 48 kHz mono S16_LE to 16 kHz mono S16_LE (anti-aliased). */
    fun decimate48kTo16k(pcm48k: ByteArray): ByteArray {
      val inSamples = pcm48k.size / 2
      val outSamples = inSamples / 3
      if (outSamples <= 0) return ByteArray(0)
      val out = ByteArray(outSamples * 2)
      for (i in 0 until outSamples) {
        val b = i * 3
        var sum = 0
        for (k in 0 until 3) {
          val idx = (b + k) * 2
          sum += (pcm48k[idx + 1].toInt() shl 8) or (pcm48k[idx].toInt() and 0xFF)
        }
        val avg = (sum / 3).coerceIn(-32768, 32767)
        out[i * 2] = (avg and 0xFF).toByte()
        out[i * 2 + 1] = ((avg shr 8) and 0xFF).toByte()
      }
      return out
    }

    private fun applyGain(pcmS16Le: ByteArray, gain: Float): ByteArray {
      if (gain >= 0.99f && gain <= 1.01f) return pcmS16Le
      val out = pcmS16Le.copyOf()
      val n = out.size / 2
      for (i in 0 until n) {
        val s = (out[i * 2 + 1].toInt() shl 8) or (out[i * 2].toInt() and 0xFF)
        val scaled = (s * gain).toInt().coerceIn(-32767, 32767)
        out[i * 2] = (scaled and 0xFF).toByte()
        out[i * 2 + 1] = ((scaled shr 8) and 0xFF).toByte()
      }
      return out
    }

    fun computeRmsNormalized(pcmS16Le: ByteArray): Float {
      val n = pcmS16Le.size / 2
      if (n <= 0) return 0f
      var sumSq = 0.0
      for (i in 0 until n) {
        val s = (pcmS16Le[i * 2 + 1].toInt() shl 8) or (pcmS16Le[i * 2].toInt() and 0xFF)
        sumSq += s.toDouble() * s.toDouble()
      }
      return (sqrt(sumSq / n) / 32768.0).toFloat().coerceIn(0f, 1f)
    }

    fun encodeFrame(type: Byte, payload: ByteArray, tsMs: Long = System.currentTimeMillis()): ByteArray {
      val bb = ByteBuffer.allocate(13 + payload.size).order(ByteOrder.BIG_ENDIAN)
      bb.put(type)
      bb.putInt(payload.size)
      bb.putLong(tsMs)
      if (payload.isNotEmpty()) bb.put(payload)
      return bb.array()
    }

    fun decodeFrame(frame: ByteArray): Triple<Byte, Long, ByteArray> {
      if (frame.size < 13) throw IOException("Audio frame too short: ${frame.size}")
      val bb = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
      val type = bb.get()
      val len = bb.getInt()
      val ts = bb.getLong()
      if (len < 0 || 13 + len > frame.size) throw IOException("Audio frame truncated: len=$len size=${frame.size}")
      val payload = if (len > 0) frame.copyOfRange(13, 13 + len) else ByteArray(0)
      return Triple(type, ts, payload)
    }

    /**
     * Generates a clean, valid 44-byte-header WAV file (48 kHz mono S16_LE) containing a pleasant
     * two-tone C5 (523.25 Hz) -> E5 (659.25 Hz) confirmation chime with smooth 20 ms fade-in/out.
     */
    fun makeTestChimeWav48k(durationMs: Int = 550, amplitude: Float = 0.20f): ByteArray {
      val clampedMs = durationMs.coerceIn(100, 3_000)
      val clampedAmp = amplitude.coerceIn(0.01f, 0.95f)
      val totalSamples = (DUCK_PCM_RATE * clampedMs) / 1_000
      val halfSamples = totalSamples / 2
      val fadeSamples = min(DUCK_PCM_RATE * 20 / 1_000, maxOf(1, halfSamples / 3)) // 20 ms fade
      val dataBytes = totalSamples * 2
      val wav = ByteArray(44 + dataBytes)
      val bb = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)

      // RIFF/WAVE header (44 bytes)
      wav[0] = 'R'.code.toByte(); wav[1] = 'I'.code.toByte(); wav[2] = 'F'.code.toByte(); wav[3] = 'F'.code.toByte()
      bb.putInt(4, 36 + dataBytes)
      wav[8] = 'W'.code.toByte(); wav[9] = 'A'.code.toByte(); wav[10] = 'V'.code.toByte(); wav[11] = 'E'.code.toByte()
      wav[12] = 'f'.code.toByte(); wav[13] = 'm'.code.toByte(); wav[14] = 't'.code.toByte(); wav[15] = ' '.code.toByte()
      bb.putInt(16, 16) // PCM fmt chunk size
      bb.putShort(20, 1) // AudioFormat = PCM
      bb.putShort(22, 1) // NumChannels = 1 (mono)
      bb.putInt(24, DUCK_PCM_RATE) // SampleRate = 48000
      bb.putInt(28, DUCK_PCM_RATE * 2) // ByteRate = 48000 * 1 * 2
      bb.putShort(32, 2) // BlockAlign = 2
      bb.putShort(34, 16) // BitsPerSample = 16
      wav[36] = 'd'.code.toByte(); wav[37] = 'a'.code.toByte(); wav[38] = 't'.code.toByte(); wav[39] = 'a'.code.toByte()
      bb.putInt(40, dataBytes)

      val c5Hz = 523.25
      val e5Hz = 659.25
      val maxVal = 32767.0 * clampedAmp
      for (i in 0 until totalSamples) {
        val inSecondHalf = i >= halfSamples
        val freq = if (inSecondHalf) e5Hz else c5Hz
        val segPos = if (inSecondHalf) i - halfSamples else i
        val segLen = if (inSecondHalf) totalSamples - halfSamples else halfSamples
        val envIn = if (segPos < fadeSamples) segPos.toDouble() / fadeSamples else 1.0
        val envOut = if (segPos >= segLen - fadeSamples) (segLen - 1 - segPos).coerceAtLeast(0).toDouble() / fadeSamples else 1.0
        val env = min(envIn, envOut)
        val sample = (sin(2.0 * PI * freq * i / DUCK_PCM_RATE) * maxVal * env)
          .toInt()
          .coerceIn(-32767, 32767)
        bb.putShort(44 + i * 2, sample.toShort())
      }
      return wav
    }
  }

  private val sessionGen = AtomicLong(0L)
  private val connectedFlag = AtomicBoolean(false)
  private val writeLock = Any()
  private val speakerStreamActive = AtomicBoolean(false)
  @Volatile var volumeScale: Float = 0.80f
  @Volatile private var socket: Socket? = null
  @Volatile private var session: NoiseTransportSession? = null
  @Volatile private var outStream: DataOutputStream? = null
  @Volatile private var onMicPcm16k: ((ByteArray, Float) -> Unit)? = null
  @Volatile private var onMicPcmRaw48k: ((ByteArray) -> Unit)? = null

  val isConnected: Boolean get() = connectedFlag.get()

  suspend fun connect(
    host: String,
    setupCode: ParsedSetupCode,
    port: Int = PollenProtocol.AUDIO_BRIDGE_PORT,
    timeoutMs: Int = 3_500,
  ): Result<Unit> = withContext(Dispatchers.IO) {
    disconnect()
    var sock: Socket? = null
    try {
      sock = Socket()
      sock.connect(InetSocketAddress(host, port), timeoutMs)
      sock.soTimeout = 8_000
      val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
      val out = DataOutputStream(BufferedOutputStream(sock.outputStream))
      val sec = PollenNoise.appHandshake(inp, out, setupCode.psk, setupCode.robotId)
      sock.soTimeout = 0

      val myGen = sessionGen.incrementAndGet()
      socket = sock
      session = sec
      outStream = out
      connectedFlag.set(true)

      Thread({
        try {
          while (connectedFlag.get() && sessionGen.get() == myGen) {
            val ct = PollenNoise.readRecord(inp)
            val pt = sec.open(ct)
            val (type, _, payload) = decodeFrame(pt)
            if (type == MSG_CAPTURE_PCM && payload.isNotEmpty()) {
              onMicPcmRaw48k?.invoke(payload)
              val cb16 = onMicPcm16k
              if (cb16 != null) {
                val pcm16k = decimate48kTo16k(payload)
                val rms = computeRmsNormalized(pcm16k)
                cb16.invoke(pcm16k, rms)
              }
            }
          }
        } catch (_: Exception) {
        } finally {
          if (sessionGen.get() == myGen) {
            connectedFlag.set(false)
          }
        }
      }, "duck-noise-audio-reader").apply {
        isDaemon = true
        start()
      }

      // 15-second keepalive ping prevents NAT/Wi-Fi idle teardown of Port 9446 audio bridge
      Thread({
        try {
          while (connectedFlag.get() && sessionGen.get() == myGen) {
            Thread.sleep(15_000L)
            if (connectedFlag.get() && sessionGen.get() == myGen) {
              sendEncryptedFrame(MSG_PING)
            }
          }
        } catch (_: Exception) {
        }
      }, "duck-noise-audio-keepalive").apply {
        isDaemon = true
        start()
      }

      Result.success(Unit)
    } catch (e: CancellationException) {
      try { sock?.close() } catch (_: Exception) {}
      disconnect()
      throw e
    } catch (e: Exception) {
      try { sock?.close() } catch (_: Exception) {}
      disconnect()
      Result.failure(e)
    }
  }

  private fun sendEncryptedFrame(type: Byte, payload: ByteArray = ByteArray(0)): Boolean {
    val sec = session ?: return false
    val out = outStream ?: return false
    if (!connectedFlag.get()) return false
    return try {
      val plain = encodeFrame(type, payload)
      synchronized(writeLock) {
        PollenNoise.writeRecord(out, sec.seal(plain))
      }
      true
    } catch (_: Exception) {
      disconnect()
      false
    }
  }

  fun startMicCapture(listener: (pcm16k: ByteArray, rms: Float) -> Unit): Boolean {
    onMicPcm16k = listener
    return sendEncryptedFrame(MSG_CAPTURE_START)
  }

  /** Captures live audio from the duck's mic resampled to targetRateHz (16000 for Gemini, 24000 for OpenAI). */
  fun startMicCaptureForRate(targetRateHz: Int, listener: (ByteArray) -> Unit): Boolean {
    onMicPcmRaw48k = { pcm48k ->
      val converted = if (targetRateHz == STT_PCM_RATE) {
        decimate48kTo16k(pcm48k)
      } else {
        resampleS16LeMono(pcm48k, DUCK_PCM_RATE, targetRateHz)
      }
      if (converted.isNotEmpty()) listener(converted)
    }
    return sendEncryptedFrame(MSG_CAPTURE_START)
  }

  fun stopMicCapture() {
    onMicPcm16k = null
    onMicPcmRaw48k = null
    sendEncryptedFrame(MSG_CAPTURE_STOP)
  }

  fun flushSpeaker() {
    speakerStreamActive.set(false)
    sendEncryptedFrame(MSG_PLAY_FLUSH)
  }

  /** Streams a live 24 kHz mono PCM chunk (from Gemini Live / OpenAI Realtime) directly to the duck's speaker. */
  fun streamPcm24kChunk(pcm24k: ByteArray, onBeakOpen: ((Float) -> Unit)? = null): Boolean {
    if (!connectedFlag.get() || pcm24k.isEmpty()) return false
    if (speakerStreamActive.compareAndSet(false, true)) {
      if (!sendEncryptedFrame(MSG_PLAY_START)) {
        speakerStreamActive.set(false)
        return false
      }
    }
    // Compute vivid beak opening from PRE-volume PCM so the beak moves visibly even at low volume!
    val rawRms = computeRmsNormalized(pcm24k)
    val beakTarget = if (rawRms < 0.015f) 0f else min(1.0f, (rawRms * 6.5f).coerceIn(0.22f, 1.0f))
    onBeakOpen?.invoke(beakTarget)

    val pcm48k = applyGain(resampleS16LeMono(pcm24k, 24_000, DUCK_PCM_RATE), volumeScale)
    var offset = 0
    while (offset < pcm48k.size && connectedFlag.get()) {
      val end = min(pcm48k.size, offset + CHUNK_BYTES_48K)
      val chunk = pcm48k.copyOfRange(offset, end)
      if (!sendEncryptedFrame(MSG_PLAY_PCM, chunk)) {
        speakerStreamActive.set(false)
        return false
      }
      offset = end
    }
    return true
  }

  fun endSpeakerStream() {
    if (speakerStreamActive.compareAndSet(true, false)) {
      sendEncryptedFrame(MSG_PLAY_STOP)
    }
  }

  /**
   * Plays a WAV synthesized in RAM directly over the duck's own speaker (48 kHz mono S16_LE)
   * while emitting vivid real-time beak open values (0..1.0) computed from PRE-volume audio energy!
   */
  suspend fun playWavOnDuckSpeaker(
    wavBytes: ByteArray,
    onBeakOpen: (Float) -> Unit,
  ): Boolean = withContext(Dispatchers.IO) {
    if (!connectedFlag.get()) return@withContext false
    val (srcRate, rawPcm) = parseWavPcm(wavBytes)
    if (rawPcm.isEmpty()) return@withContext false
    val raw48k = resampleS16LeMono(rawPcm, srcRate, DUCK_PCM_RATE)
    val pcm48k = applyGain(raw48k, volumeScale)
    if (!sendEncryptedFrame(MSG_PLAY_START)) return@withContext false
    try {
      var offset = 0
      var ema = 0f
      var step = 0
      while (offset < pcm48k.size && connectedFlag.get()) {
        val end = min(pcm48k.size, offset + CHUNK_BYTES_48K)
        val chunk = pcm48k.copyOfRange(offset, end)
        if (!sendEncryptedFrame(MSG_PLAY_PCM, chunk)) return@withContext false
        // Measure PRE-volume energy so beak flaps clearly even at 30-50 % speaker volume!
        val rawChunk = raw48k.copyOfRange(offset, min(raw48k.size, end))
        val rms = computeRmsNormalized(rawChunk)
        val target = if (rms < 0.015f) 0f else min(1.0f, rms * 6.8f)
        ema = 0.62f * target + 0.38f * ema
        if (step % 2 == 0) { // ~25 Hz crisp beak updates
          onBeakOpen(ema)
        }
        step++
        offset = end
        delay(18L)
      }
      sendEncryptedFrame(MSG_PLAY_STOP)
      onBeakOpen(0f)
      true
    } catch (e: CancellationException) {
      onBeakOpen(0f)
      throw e
    } catch (_: Exception) {
      onBeakOpen(0f)
      false
    }
  }

  /** Plays the built-in 48 kHz two-tone confirmation chime over the duck's speaker. */
  suspend fun playTestChimeOnDuck(onBeakOpen: (Float) -> Unit = {}): Boolean =
    playWavOnDuckSpeaker(makeTestChimeWav48k(), onBeakOpen)

  fun disconnect() {
    sessionGen.incrementAndGet()
    connectedFlag.set(false)
    speakerStreamActive.set(false)
    onMicPcm16k = null
    onMicPcmRaw48k = null
    try { socket?.close() } catch (_: Exception) {}
    socket = null
    session = null
    outStream = null
  }
}
