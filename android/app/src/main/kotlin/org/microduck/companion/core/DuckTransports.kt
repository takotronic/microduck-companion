package org.microduck.companion.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.math.min
import kotlin.math.sqrt

/** Official Pollen Robotics Microduck v0.25.1 BLE GATT & LAN protocol constants. */
object PollenProtocol {
  val BLE_SERVICE_UUID: UUID = UUID.fromString("6f5d2a10-3b47-4c8e-9a1f-2d7e8c4b6019")
  val BLE_RPC_CHAR_UUID: UUID = UUID.fromString("6f5d2a11-3b47-4c8e-9a1f-2d7e8c4b6019")
  const val GATEWAY_PORT: Int = 9443
  const val WIFI_RPC_LANE_PORT: Int = 9444
  const val AUDIO_BRIDGE_PORT: Int = 9446
  const val NOISE_PATTERN: String = "Noise_NNpsk0_25519_ChaChaPoly_SHA256"
}

/**
 * Android Keystore-backed storage for the Microduck setup code (md1:<id>:<64hex>) and LAN IP.
 * Never exported in sync bundles and excluded from Android Auto Backup.
 */
class KeystoreCredentialStore(context: Context) {
  private val prefs = context.getSharedPreferences("microduck_secure_creds", Context.MODE_PRIVATE)
  private val keyAlias = "microduck_setup_code_aes_key_v1"

  private fun getOrCreateKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
    return generateFreshKey()
  }

  private fun generateFreshKey(): SecretKey {
    val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    gen.init(
      KeyGenParameterSpec.Builder(
        keyAlias,
        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
      )
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    )
    return gen.generateKey()
  }

  private fun recreateKeyAfterInvalidation(): SecretKey {
    runCatching {
      val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
      if (ks.containsAlias(keyAlias)) {
        ks.deleteEntry(keyAlias)
      }
    }
    return generateFreshKey()
  }

  private fun encryptWithRecovery(plaintext: ByteArray): Pair<String, String>? {
    return try {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
      val ct = cipher.doFinal(plaintext)
      Base64.encodeToString(cipher.iv, Base64.NO_WRAP) to Base64.encodeToString(ct, Base64.NO_WRAP)
    } catch (_: Exception) {
      // Recover cleanly on AndroidKeyStore invalidation without crashing
      try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, recreateKeyAfterInvalidation())
        val ct = cipher.doFinal(plaintext)
        Base64.encodeToString(cipher.iv, Base64.NO_WRAP) to Base64.encodeToString(ct, Base64.NO_WRAP)
      } catch (_: Exception) {
        null
      }
    }
  }

  fun savePairing(robotName: String, robotIp: String, setupCode: String?) {
    val editor = prefs.edit()
      .putString("robot_name", robotName.trim())
      .putString("robot_ip", robotIp.trim())
    if (!setupCode.isNullOrBlank()) {
      val enc = encryptWithRecovery(setupCode.trim().toByteArray(Charsets.UTF_8))
      if (enc != null) {
        editor.putString("code_iv", enc.first)
        editor.putString("code_ct", enc.second)
      } else {
        editor.remove("code_iv").remove("code_ct")
      }
    }
    editor.apply()
  }

  fun loadRobotName(): String = prefs.getString("robot_name", "") ?: ""
  fun loadRobotIp(): String = prefs.getString("robot_ip", "") ?: ""
  fun hasSetupCode(): Boolean = !loadSetupCode().isNullOrEmpty()

  fun loadSetupCode(): String? {
    val bytes = decryptBytes("code_iv", "code_ct") ?: return null
    return String(bytes, Charsets.UTF_8)
  }

  private fun decryptBytes(ivKey: String, ctKey: String): ByteArray? {
    val ivB64 = prefs.getString(ivKey, null) ?: return null
    val ctB64 = prefs.getString(ctKey, null) ?: return null
    return try {
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(
        Cipher.DECRYPT_MODE,
        getOrCreateKey(),
        GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
      )
      cipher.doFinal(Base64.decode(ctB64, Base64.NO_WRAP))
    } catch (_: Exception) {
      // Remove undecryptable stale ciphertext so callers stay honest
      prefs.edit().remove(ivKey).remove(ctKey).apply()
      null
    }
  }

  private fun saveEncryptedBytes(ivKey: String, ctKey: String, plaintext: ByteArray) {
    val editor = prefs.edit()
    if (plaintext.isEmpty()) {
      editor.remove(ivKey).remove(ctKey)
    } else {
      val enc = encryptWithRecovery(plaintext)
      if (enc != null) {
        editor.putString(ivKey, enc.first)
        editor.putString(ctKey, enc.second)
      } else {
        editor.remove(ivKey).remove(ctKey)
      }
    }
    editor.apply()
  }

  private fun normalizeSshHostKey(hostOrDuckId: String): String =
    hostOrDuckId.trim().lowercase().replace(Regex("[^a-z0-9._-]"), "_")

  fun savePinnedSshHostKey(hostOrDuckId: String, sha256Fingerprint: String) {
    val norm = normalizeSshHostKey(hostOrDuckId)
    val fp = sha256Fingerprint.trim()
    if (norm.isEmpty() || fp.isEmpty()) return
    saveEncryptedBytes("ssh_fp_${norm}_iv", "ssh_fp_${norm}_ct", fp.toByteArray(Charsets.UTF_8))
  }

  fun loadPinnedSshHostKey(hostOrDuckId: String): String? {
    val norm = normalizeSshHostKey(hostOrDuckId)
    if (norm.isEmpty()) return null
    val bytes = decryptBytes("ssh_fp_${norm}_iv", "ssh_fp_${norm}_ct") ?: return null
    return String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
  }

  fun clearPinnedSshHostKey(hostOrDuckId: String) {
    val norm = normalizeSshHostKey(hostOrDuckId)
    if (norm.isEmpty()) return
    prefs.edit()
      .remove("ssh_fp_${norm}_iv")
      .remove("ssh_fp_${norm}_ct")
      .apply()
  }

  fun saveSshEd25519Keypair(privateKeyPem: ByteArray, publicKeyOpenSsh: String) {
    if (privateKeyPem.isEmpty() || publicKeyOpenSsh.isBlank()) return
    val encPriv = encryptWithRecovery(privateKeyPem)
    val encPub = encryptWithRecovery(publicKeyOpenSsh.trim().toByteArray(Charsets.UTF_8))
    val editor = prefs.edit()
    if (encPriv != null && encPub != null) {
      editor.putString("ssh_ed25519_priv_iv", encPriv.first)
      editor.putString("ssh_ed25519_priv_ct", encPriv.second)
      editor.putString("ssh_ed25519_pub_iv", encPub.first)
      editor.putString("ssh_ed25519_pub_ct", encPub.second)
    } else {
      editor.remove("ssh_ed25519_priv_iv").remove("ssh_ed25519_priv_ct")
      editor.remove("ssh_ed25519_pub_iv").remove("ssh_ed25519_pub_ct")
    }
    editor.apply()
  }

  fun loadSshEd25519PrivateKey(): ByteArray? =
    decryptBytes("ssh_ed25519_priv_iv", "ssh_ed25519_priv_ct")?.takeIf { it.isNotEmpty() }

  fun loadSshEd25519PublicKey(): String? {
    val bytes = decryptBytes("ssh_ed25519_pub_iv", "ssh_ed25519_pub_ct") ?: return null
    return String(bytes, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
  }

  fun clearAll() {
    prefs.edit().clear().apply()
  }

  fun saveApiKey(provider: String, apiKey: String) {
    val clean = apiKey.trim()
    saveEncryptedBytes("api_${provider}_iv", "api_${provider}_ct", clean.toByteArray(Charsets.UTF_8))
  }

  fun hasApiKey(provider: String): Boolean = !loadApiKey(provider).isNullOrEmpty()

  fun loadApiKey(provider: String): String? {
    val bytes = decryptBytes("api_${provider}_iv", "api_${provider}_ct") ?: return null
    return String(bytes, Charsets.UTF_8)
  }

  fun maskedApiKey(provider: String): String {
    val raw = loadApiKey(provider) ?: return ""
    return if (raw.length <= 8) "••••" else "${raw.take(4)}…${raw.takeLast(4)}"
  }

  fun allMaskedApiKeys(): Map<String, String> =
    listOf("openai", "gemini", "anthropic", "openrouter", "groq", "mistral", "local_lan")
      .associateWith { maskedApiKey(it) }
}

interface DuckTransport {
  val isSimulated: Boolean
  fun getTelemetry(): RobotTelemetry
  fun sendRpc(method: String, params: Map<String, Any>): Map<String, Any>
}

/** Deterministic simulator adapter — always explicitly flagged isSimulated=true. */
class SimulatorDuckTransport : DuckTransport {
  override val isSimulated: Boolean = true
  private var posture: Posture = Posture.SITTING
  private var batteryPct: Int = 86
  private var motorTempC: Float = 38.0f
  var connected: Boolean = true
  val sentCommands: MutableList<Pair<String, Map<String, Any>>> = mutableListOf()

  override fun getTelemetry(): RobotTelemetry = RobotTelemetry(
    connected = connected,
    posture = posture,
    motorsEnabled = true,
    batteryPct = batteryPct,
    motorTempC = motorTempC,
    pickedUp = false,
    fallen = posture == Posture.FALLEN,
    busyAction = null,
    lastUpdatedMs = System.currentTimeMillis(),
    isSimulated = true,
  )

  override fun sendRpc(method: String, params: Map<String, Any>): Map<String, Any> {
    if (!connected) return mapOf("ok" to false, "simulated" to true, "error" to "disconnected")
    sentCommands.add(method to params)
    if (method == "robot.do" && params["skill"] == "sit_toggle") {
      posture = if (posture == Posture.SITTING) Posture.STANDING else Posture.SITTING
      return mapOf("ok" to true, "simulated" to true, "posture" to posture.code)
    }
    return mapOf("ok" to true, "simulated" to true, "method" to method)
  }
}

/**
 * Direct LAN reachability probe & TLS 1.3 mTLS audio bridge client for standalone Android operation
 * (no laptop, no USB, no ADB, no cloud).
 */
object DuckLanAudioClient {
  private const val MSG_PLAY_START: Byte = 0x11
  private const val MSG_PLAY_PCM: Byte = 0x12
  private const val MSG_PLAY_STOP: Byte = 0x14
  private const val MSG_PING: Byte = 0x30

  suspend fun probeTcpReachable(host: String, port: Int, timeoutMs: Int = 2_000): Boolean =
    withContext(Dispatchers.IO) {
      if (host.isBlank()) return@withContext false
      try {
        Socket().use { s ->
          s.connect(InetSocketAddress(host, port), timeoutMs)
          true
        }
      } catch (_: Exception) {
        false
      }
    }

  /** Streams 48 kHz mono S16_LE PCM blocks over TLS 1.3 mTLS to duck-audio-bridge. */
  suspend fun streamPcmOverTls(
    sslContext: SSLContext,
    host: String,
    port: Int = PollenProtocol.AUDIO_BRIDGE_PORT,
    pcm48k: ByteArray,
  ): Boolean = withContext(Dispatchers.IO) {
    try {
      val sock = sslContext.socketFactory.createSocket() as SSLSocket
      sock.enabledProtocols = arrayOf("TLSv1.3")
      sock.connect(InetSocketAddress(host, port), 3_000)
      sock.soTimeout = 5_000
      sock.startHandshake()
      sock.use { tls ->
        val out = DataOutputStream(tls.outputStream)
        val inp = DataInputStream(tls.inputStream)
        // Read initial status frame
        val statusType = inp.readByte()
        val statusLen = inp.readInt()
        inp.readLong()
        if (statusLen > 0) inp.skipBytes(statusLen)
        if (statusType == 0x20.toByte()) {
          writeFrame(out, MSG_PLAY_START, ByteArray(0))
          var offset = 0
          val chunk = 1920 // 20 ms @ 48 kHz S16_LE mono
          while (offset < pcm48k.size) {
            val len = min(chunk, pcm48k.size - offset)
            writeFrame(out, MSG_PLAY_PCM, pcm48k.copyOfRange(offset, offset + len))
            offset += len
          }
          writeFrame(out, MSG_PLAY_STOP, ByteArray(0))
          out.flush()
          true
        } else {
          false
        }
      }
    } catch (_: Exception) {
      false
    }
  }

  private fun writeFrame(out: DataOutputStream, type: Byte, payload: ByteArray) {
    out.writeByte(type.toInt())
    out.writeInt(payload.size)
    out.writeLong(System.currentTimeMillis())
    if (payload.isNotEmpty()) out.write(payload)
  }

  /** Computes bounded smoothed beak envelope (0..maxOpen) from actual PCM audio, closing cleanly at 0.0. */
  fun computeMouthEnvelope(pcmS16Le: ByteArray, rate: Int = 48000, stepHz: Int = 12, maxOpen: Float = 0.75f): List<Float> {
    val sampleCount = pcmS16Le.size / 2
    if (sampleCount == 0) return listOf(0f)
    val hop = maxOf(1, rate / stepHz)
    var ema = 0f
    val out = mutableListOf<Float>()
    var idx = 0
    while (idx < sampleCount) {
      val end = min(sampleCount, idx + hop)
      var sumSq = 0.0
      for (i in idx until end) {
        val lo = pcmS16Le[i * 2].toInt() and 0xFF
        val hi = pcmS16Le[i * 2 + 1].toInt()
        val s = (hi shl 8) or lo
        sumSq += s.toDouble() * s.toDouble()
      }
      val rms = sqrt(sumSq / maxOf(1, end - idx)).toFloat() / 32768f
      val target = min(maxOpen, rms * 3.2f)
      ema = 0.45f * target + 0.55f * ema
      out.add(ema)
      idx += hop
    }
    out.add(0f)
    return out
  }
}
