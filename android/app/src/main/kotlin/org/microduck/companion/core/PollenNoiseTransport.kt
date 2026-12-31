package org.microduck.companion.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parsed Pollen Robotics Microduck setup code (`md1:<robot_id>:<64hex>`, optionally prefixed
 * with the 18-digit box serial `<18digits>:md1:<robot_id>:<64hex>`).
 *
 * IMPORTANT: `robotId` is the robot's factory first name derived from its SoC serial
 * (e.g. `duck-ab12`) — it stays bound into the Noise prologue even after renaming the duck!
 */
data class ParsedSetupCode(
  val robotId: String,
  val psk: ByteArray,
  val canonicalCode: String,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is ParsedSetupCode) return false
    return robotId == other.robotId && psk.contentEquals(other.psk) && canonicalCode == other.canonicalCode
  }

  override fun hashCode(): Int {
    var result = robotId.hashCode()
    result = 31 * result + psk.contentHashCode()
    result = 31 * result + canonicalCode.hashCode()
    return result
  }

  override fun toString(): String =
    "ParsedSetupCode(robotId=$robotId, psk=[REDACTED], canonicalCode=[REDACTED])"
}

object PollenSetupCodeParser {
  private val SETUP_CODE_REGEX = Regex(
    """^(?:\d{18}:)?(md1:([A-Za-z0-9._-]{1,128}):([0-9a-fA-F]{64}))$"""
  )

  fun parse(raw: String?): ParsedSetupCode? {
    val trimmed = raw?.trim() ?: return null
    val match = SETUP_CODE_REGEX.matchEntire(trimmed) ?: return null
    val canonical = match.groupValues[1]
    val robotId = match.groupValues[2]
    val hex = match.groupValues[3]
    val psk = ByteArray(32)
    for (i in 0 until 32) {
      psk[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
    return ParsedSetupCode(robotId = robotId, psk = psk, canonicalCode = canonical)
  }
}

/**
 * Deterministic, pure-Kotlin RFC 7748 X25519 Montgomery ladder.
 * Avoids Android API-level and JCA provider discrepancies across JVM 21 and Android API 29–37.
 */
object X25519 {
  private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
  private val A24: BigInteger = BigInteger.valueOf(121665)
  private val BASEPOINT: ByteArray = ByteArray(32).apply { this[0] = 9 }
  private val RNG = SecureRandom()

  fun generatePrivateKey(): ByteArray {
    val priv = ByteArray(32)
    RNG.nextBytes(priv)
    clamp(priv)
    return priv
  }

  fun publicFromPrivate(privateKey: ByteArray): ByteArray = scalarMult(privateKey, BASEPOINT)

  fun scalarMult(scalar: ByteArray, uCoord: ByteArray): ByteArray {
    require(scalar.size == 32 && uCoord.size == 32) { "X25519 requires 32-byte inputs" }
    val kBytes = scalar.copyOf()
    clamp(kBytes)
    val k = decodeLittleEndian(kBytes)

    val uBytes = uCoord.copyOf()
    uBytes[31] = (uBytes[31].toInt() and 0x7F).toByte()
    val x1 = decodeLittleEndian(uBytes).mod(P)

    var x2 = BigInteger.ONE
    var z2 = BigInteger.ZERO
    var x3 = x1
    var z3 = BigInteger.ONE
    var swap = 0

    for (t in 254 downTo 0) {
      val kt = if (k.testBit(t)) 1 else 0
      swap = swap xor kt
      if (swap != 0) {
        val tx = x2; x2 = x3; x3 = tx
        val tz = z2; z2 = z3; z3 = tz
      }
      swap = kt

      val a = x2.add(z2).mod(P)
      val aa = a.multiply(a).mod(P)
      val b = x2.subtract(z2).mod(P)
      val bb = b.multiply(b).mod(P)
      val e = aa.subtract(bb).mod(P)
      val c = x3.add(z3).mod(P)
      val d = x3.subtract(z3).mod(P)
      val da = d.multiply(a).mod(P)
      val cb = c.multiply(b).mod(P)

      val daPlusCb = da.add(cb).mod(P)
      val daMinusCb = da.subtract(cb).mod(P)
      x3 = daPlusCb.multiply(daPlusCb).mod(P)
      z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P)
      x2 = aa.multiply(bb).mod(P)
      z2 = e.multiply(aa.add(A24.multiply(e)).mod(P)).mod(P)
    }

    if (swap != 0) {
      val tx = x2; x2 = x3; x3 = tx
      val tz = z2; z2 = z3; z3 = tz
    }

    val res = x2.multiply(z2.modPow(P.subtract(BigInteger.TWO), P)).mod(P)
    return encodeLittleEndian(res)
  }

  private fun clamp(k: ByteArray) {
    k[0] = (k[0].toInt() and 248).toByte()
    k[31] = (k[31].toInt() and 127).toByte()
    k[31] = (k[31].toInt() or 64).toByte()
  }

  private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
    val be = ByteArray(bytes.size)
    for (i in bytes.indices) be[bytes.size - 1 - i] = bytes[i]
    return BigInteger(1, be)
  }

  private fun encodeLittleEndian(value: BigInteger): ByteArray {
    val out = ByteArray(32)
    val be = value.toByteArray()
    var dst = 0
    for (i in be.size - 1 downTo 0) {
      if (dst >= 32) break
      out[dst++] = be[i]
    }
    return out
  }
}

/**
 * Exact implementation of Pollen's `duck-auth` protocol:
 * `Noise_NNpsk0_25519_ChaChaPoly_SHA256` with prologue `"microduck-ble-auth-v1:<robot_id>"`
 * and encrypted client/robot confirmation records (`duck-auth/src/lib.rs` & `tcp.rs`).
 */
class NoiseCipherState(private val key: ByteArray) {
  private var nonce: Long = 0L

  private fun nextNonce12(): ByteArray {
    val n = nonce
    if (n == -1L) throw SecurityException("Noise nonce exhausted")
    nonce = n + 1L
    return ByteBuffer.allocate(12)
      .order(ByteOrder.LITTLE_ENDIAN)
      .putInt(0)
      .putLong(n)
      .array()
  }

  fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("ChaCha20-Poly1305")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nextNonce12()))
    if (ad.isNotEmpty()) cipher.updateAAD(ad)
    return cipher.doFinal(plaintext)
  }

  fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
    if (ciphertext.size < 16) throw SecurityException("Ciphertext too short")
    val cipher = Cipher.getInstance("ChaCha20-Poly1305")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nextNonce12()))
    if (ad.isNotEmpty()) cipher.updateAAD(ad)
    return cipher.doFinal(ciphertext)
  }
}

class NoiseTransportSession(
  private val sendCipher: NoiseCipherState,
  private val recvCipher: NoiseCipherState,
) {
  private val sendLock = Any()
  private val recvLock = Any()
  @Volatile private var closed = false

  fun seal(plaintext: ByteArray): ByteArray = synchronized(sendLock) {
    if (closed) throw IOException("Noise session closed")
    if (plaintext.size > PollenNoise.MAX_RECORD - 16) throw IOException("Plaintext exceeds record limit")
    try {
      sendCipher.encryptWithAd(ByteArray(0), plaintext)
    } catch (e: Exception) {
      closed = true
      throw IOException("Noise seal failed", e)
    }
  }

  fun open(ciphertext: ByteArray): ByteArray = synchronized(recvLock) {
    if (closed) throw IOException("Noise session closed")
    if (ciphertext.size > PollenNoise.MAX_RECORD) throw IOException("Ciphertext exceeds record limit")
    try {
      recvCipher.decryptWithAd(ByteArray(0), ciphertext)
    } catch (e: Exception) {
      closed = true
      throw IOException("Noise open failed (auth tag mismatch)", e)
    }
  }
}

object PollenNoise {
  private const val PROTOCOL_NAME = "Noise_NNpsk0_25519_ChaChaPoly_SHA256"
  private val CLIENT_CONFIRM = "microduck client confirmed v1".toByteArray(Charsets.UTF_8)
  private val ROBOT_CONFIRM = "microduck robot confirmed v1".toByteArray(Charsets.UTF_8)
  const val MAX_RECORD: Int = 16 * 1024

  private class SymmetricState(robotId: String) {
    var ck: ByteArray
    var h: ByteArray
    var cipher: NoiseCipherState? = null

    init {
      require(robotId.isNotEmpty() && robotId.length <= 128 && robotId.all { it.code < 128 }) {
        "Invalid robot_id"
      }
      val nameBytes = PROTOCOL_NAME.toByteArray(Charsets.UTF_8)
      h = if (nameBytes.size <= 32) {
        ByteArray(32).also { System.arraycopy(nameBytes, 0, it, 0, nameBytes.size) }
      } else {
        sha256(nameBytes)
      }
      ck = h.copyOf()
      mixHash("microduck-ble-auth-v1:$robotId".toByteArray(Charsets.UTF_8))
    }

    fun mixHash(data: ByteArray) {
      val md = MessageDigest.getInstance("SHA-256")
      md.update(h)
      md.update(data)
      h = md.digest()
    }

    fun mixKey(ikm: ByteArray) {
      val (newCk, tempK) = hkdf2(ck, ikm)
      ck = newCk
      cipher = NoiseCipherState(tempK)
    }

    fun mixKeyAndHash(ikm: ByteArray) {
      val (newCk, tempH, tempK) = hkdf3(ck, ikm)
      ck = newCk
      mixHash(tempH)
      cipher = NoiseCipherState(tempK)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray {
      val c = cipher
      val out = if (c != null) c.encryptWithAd(h, plaintext) else plaintext.copyOf()
      mixHash(out)
      return out
    }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray {
      val c = cipher
      val out = if (c != null) c.decryptWithAd(h, ciphertext) else ciphertext.copyOf()
      mixHash(ciphertext)
      return out
    }

    fun split(initiator: Boolean): NoiseTransportSession {
      val (k1, k2) = hkdf2(ck, ByteArray(0))
      val c1 = NoiseCipherState(k1)
      val c2 = NoiseCipherState(k2)
      return if (initiator) NoiseTransportSession(c1, c2) else NoiseTransportSession(c2, c1)
    }
  }

  private fun sha256(data: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(data)

  private fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    for (p in parts) mac.update(p)
    return mac.doFinal()
  }

  private fun hkdf2(ck: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
    val tempKey = hmacSha256(ck, ikm)
    val out1 = hmacSha256(tempKey, byteArrayOf(0x01))
    val out2 = hmacSha256(tempKey, out1, byteArrayOf(0x02))
    return out1 to out2
  }

  private fun hkdf3(ck: ByteArray, ikm: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    val tempKey = hmacSha256(ck, ikm)
    val out1 = hmacSha256(tempKey, byteArrayOf(0x01))
    val out2 = hmacSha256(tempKey, out1, byteArrayOf(0x02))
    val out3 = hmacSha256(tempKey, out2, byteArrayOf(0x03))
    return Triple(out1, out2, out3)
  }

  private fun isAllZero(bytes: ByteArray): Boolean {
    var acc = 0
    for (b in bytes) acc = acc or (b.toInt() and 0xFF)
    return acc == 0
  }

  /** Initiator handshake state (`ClientStart` in `duck-auth`). */
  class Initiator private constructor(
    private val ss: SymmetricState,
    private val ePriv: ByteArray,
  ) {
    fun finish(robotResponse: ByteArray): Pair<NoiseTransportSession, ByteArray> {
      if (robotResponse.size != 48) throw IOException("Invalid robot handshake length: ${robotResponse.size}")
      val rePub = robotResponse.copyOfRange(0, 32)
      val tag = robotResponse.copyOfRange(32, 48)
      ss.mixHash(rePub)
      ss.mixKey(rePub) // Noise §9.2 PSK modifier rule
      val dh = X25519.scalarMult(ePriv, rePub)
      if (isAllZero(dh)) throw IOException("Invalid X25519 peer key")
      ss.mixKey(dh)
      val payload = ss.decryptAndHash(tag)
      if (payload.isNotEmpty()) throw IOException("Unexpected handshake payload")
      val session = ss.split(initiator = true)
      val proof = session.seal(CLIENT_CONFIRM)
      return session to proof
    }

    companion object {
      fun begin(psk: ByteArray, robotId: String): Pair<Initiator, ByteArray> {
        require(psk.size == 32) { "PSK must be 32 bytes" }
        val ss = SymmetricState(robotId)
        ss.mixKeyAndHash(psk)
        val ePriv = X25519.generatePrivateKey()
        val ePub = X25519.publicFromPrivate(ePriv)
        ss.mixHash(ePub)
        ss.mixKey(ePub) // Noise §9.2 PSK modifier rule
        val tag = ss.encryptAndHash(ByteArray(0))
        return Initiator(ss, ePriv) to (ePub + tag)
      }
    }
  }

  /** Responder handshake state (`RobotConfirm` in `duck-auth` — used for loopback tests). */
  class Responder private constructor(
    private val session: NoiseTransportSession,
  ) {
    fun verifyClientConfirm(proof: ByteArray): Pair<NoiseTransportSession, ByteArray> {
      val plain = session.open(proof)
      if (!plain.contentEquals(CLIENT_CONFIRM)) throw IOException("Invalid client confirmation")
      val reply = session.seal(ROBOT_CONFIRM)
      return session to reply
    }

    companion object {
      fun respond(psk: ByteArray, robotId: String, clientFirst: ByteArray): Pair<Responder, ByteArray> {
        require(psk.size == 32) { "PSK must be 32 bytes" }
        if (clientFirst.size != 48) throw IOException("Invalid client handshake length")
        val ss = SymmetricState(robotId)
        ss.mixKeyAndHash(psk)
        val rePub = clientFirst.copyOfRange(0, 32)
        val clientTag = clientFirst.copyOfRange(32, 48)
        ss.mixHash(rePub)
        ss.mixKey(rePub)
        val clientPayload = ss.decryptAndHash(clientTag)
        if (clientPayload.isNotEmpty()) throw IOException("Unexpected client payload")

        val ePriv = X25519.generatePrivateKey()
        val ePub = X25519.publicFromPrivate(ePriv)
        ss.mixHash(ePub)
        ss.mixKey(ePub)
        val dh = X25519.scalarMult(ePriv, rePub)
        if (isAllZero(dh)) throw IOException("Invalid X25519 client key")
        ss.mixKey(dh)
        val tag = ss.encryptAndHash(ByteArray(0))
        val session = ss.split(initiator = false)
        return Responder(session) to (ePub + tag)
      }
    }
  }

  fun writeRecord(out: DataOutputStream, bytes: ByteArray) {
    if (bytes.isEmpty() || bytes.size > MAX_RECORD) throw IOException("Invalid Noise record size: ${bytes.size}")
    out.writeShort(bytes.size)
    out.write(bytes)
    out.flush()
  }

  fun readRecord(inp: DataInputStream): ByteArray {
    val size = inp.readUnsignedShort()
    if (size == 0 || size > MAX_RECORD) throw IOException("Invalid Noise record size: $size")
    val buf = ByteArray(size)
    inp.readFully(buf)
    return buf
  }

  fun appHandshake(inp: DataInputStream, out: DataOutputStream, psk: ByteArray, robotId: String): NoiseTransportSession {
    val (client, first) = Initiator.begin(psk, robotId)
    writeRecord(out, first)
    val challenge = readRecord(inp)
    val (session, proof) = client.finish(challenge)
    writeRecord(out, proof)
    val ready = readRecord(inp)
    val confirm = session.open(ready)
    if (!confirm.contentEquals(ROBOT_CONFIRM)) {
      throw IOException("Roboter-Schlüsselbestätigung ungültig")
    }
    return session
  }

  fun robotHandshake(inp: DataInputStream, out: DataOutputStream, psk: ByteArray, robotId: String): NoiseTransportSession {
    val first = readRecord(inp)
    val (robot, challenge) = Responder.respond(psk, robotId, first)
    writeRecord(out, challenge)
    val proof = readRecord(inp)
    val (session, ready) = robot.verifyClientConfirm(proof)
    writeRecord(out, ready)
    return session
  }
}

/**
 * Exponential reconnection backoff (`1s -> 2s -> 4s -> 8s -> 16s -> max 30s`) with clean reset on success.
 */
class ConnectionBackoff(
  val initialDelayMs: Long = 1_000L,
  val maxDelayMs: Long = 30_000L,
  val multiplier: Double = 2.0,
) {
  private var attempts: Int = 0
  private var currentDelayMs: Long = initialDelayMs

  @Synchronized
  fun nextDelayMs(): Long {
    val delay = currentDelayMs
    attempts++
    val next = (currentDelayMs * multiplier).toLong().coerceAtLeast(initialDelayMs)
    currentDelayMs = minOf(maxDelayMs, next)
    return delay
  }

  @Synchronized
  fun reset() {
    attempts = 0
    currentDelayMs = initialDelayMs
  }

  @Synchronized
  fun attemptCount(): Int = attempts
}

/**
 * Authenticated Wi-Fi RPC Lane client (`<robot_ip>:9444` → `duck-gateway` → `btd::lane`).
 * Speaks newline-delimited JSON-RPC 2.0 inside the Noise `NNpsk0` tunnel.
 */
class PollenWifiLaneClient {
  companion object {
    const val MAX_LINE_BUFFER_BYTES: Int = 256 * 1024 // 256 KiB cap against unbounded memory growth

    fun isAccepted(res: JSONObject?): Boolean =
      res?.optBoolean("accepted", true) ?: true

    fun rejectionReason(res: JSONObject?, fallback: String = "Befehl vom Roboter abgelehnt"): String =
      res?.optString("reason")?.takeIf { it.isNotBlank() }
        ?: res?.optString("error")?.takeIf { it.isNotBlank() }
        ?: fallback
  }

  private val nextId = AtomicLong(1L)
  private val sessionGen = AtomicLong(0L)
  private val connectedFlag = AtomicBoolean(false)
  private val writeLock = Any()
  private val pending = ConcurrentHashMap<Long, CompletableReply>()

  @Volatile private var socket: Socket? = null
  @Volatile private var session: NoiseTransportSession? = null
  @Volatile private var outStream: DataOutputStream? = null
  @Volatile private var readerThread: Thread? = null

  private class CompletableReply {
    @Volatile var value: JSONObject? = null
    @Volatile var error: String? = null
    val latch = java.util.concurrent.CountDownLatch(1)
  }

  val isConnected: Boolean
    get() = connectedFlag.get()

  suspend fun connect(
    host: String,
    setupCode: ParsedSetupCode,
    port: Int = PollenProtocol.WIFI_RPC_LANE_PORT,
    timeoutMs: Int = 6_000,
  ): Result<Unit> = withContext(Dispatchers.IO) {
    disconnect()
    var sock: Socket? = null
    try {
      sock = Socket()
      sock.connect(InetSocketAddress(host, port), timeoutMs)
      sock.soTimeout = 10_000
      val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
      val out = DataOutputStream(BufferedOutputStream(sock.outputStream))
      val sec = PollenNoise.appHandshake(inp, out, setupCode.psk, setupCode.robotId)
      sock.soTimeout = 0 // Reader loop blocks waiting for encrypted records

      val myGen = sessionGen.incrementAndGet()
      socket = sock
      session = sec
      outStream = out
      connectedFlag.set(true)

      val t = Thread({
        val lineBuf = StringBuilder()
        try {
          while (connectedFlag.get() && sessionGen.get() == myGen) {
            val ct = PollenNoise.readRecord(inp)
            val pt = sec.open(ct)
            lineBuf.append(String(pt, Charsets.UTF_8))
            if (lineBuf.length > MAX_LINE_BUFFER_BYTES) {
              throw IOException("WLAN-Lane Zeilenpuffer überschritten (>256 KiB)")
            }
            while (true) {
              val nl = lineBuf.indexOf('\n')
              if (nl < 0) break
              val line = lineBuf.substring(0, nl).trim()
              lineBuf.delete(0, nl + 1)
              if (line.isEmpty()) continue
              try {
                val obj = JSONObject(line)
                if (obj.has("id") && !obj.isNull("id")) {
                  val id = obj.optLong("id", -1L)
                  pending.remove(id)?.let { waiter ->
                    waiter.value = obj
                    waiter.latch.countDown()
                  }
                }
              } catch (_: Exception) {
                // Ignore unparseable notifications
              }
            }
          }
        } catch (_: EOFException) {
          // Clean remote close
        } catch (_: Exception) {
          // Connection lost
        } finally {
          if (sessionGen.get() == myGen) {
            failAllPending("WLAN-Lane getrennt")
            connectedFlag.set(false)
          }
        }
      }, "pollen-wifi-lane-reader")
      t.isDaemon = true
      readerThread = t
      t.start()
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

  suspend fun call(method: String, params: JSONObject? = null, timeoutMs: Long = 5_000L): Result<JSONObject> =
    withContext(Dispatchers.IO) {
      val sec = session
      val out = outStream
      if (!connectedFlag.get() || sec == null || out == null) {
        return@withContext Result.failure(IOException("Nicht mit WLAN-Lane verbunden"))
      }
      val id = nextId.getAndIncrement()
      val req = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("method", method)
        if (params != null) put("params", params)
      }
      val payload = (req.toString() + "\n").toByteArray(Charsets.UTF_8)
      val waiter = CompletableReply()
      pending[id] = waiter
      try {
        synchronized(writeLock) {
          val ct = sec.seal(payload)
          PollenNoise.writeRecord(out, ct)
        }
        val arrived = waiter.latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!arrived) {
          pending.remove(id)
          return@withContext Result.failure(IOException("Zeitüberschreitung bei $method"))
        }
        val err = waiter.error
        if (err != null) return@withContext Result.failure(IOException(err))
        val resp = waiter.value ?: return@withContext Result.failure(IOException("Leere Antwort bei $method"))
        if (resp.has("error") && !resp.isNull("error")) {
          val errObj = resp.optJSONObject("error")
          val msg = errObj?.optString("message") ?: resp.optString("error")
          return@withContext Result.failure(IOException("$method abgelehnt: $msg"))
        }
        Result.success(resp.optJSONObject("result") ?: JSONObject())
      } catch (e: CancellationException) {
        pending.remove(id)
        throw e
      } catch (e: Exception) {
        pending.remove(id)
        disconnect()
        Result.failure(e)
      }
    }

  private fun failAllPending(reason: String) {
    val keys = pending.keys.toList()
    for (k in keys) {
      pending.remove(k)?.let { w ->
        w.error = reason
        w.latch.countDown()
      }
    }
  }

  fun disconnect() {
    sessionGen.incrementAndGet()
    connectedFlag.set(false)
    failAllPending("Verbindung geschlossen")
    try { socket?.close() } catch (_: Exception) {}
    socket = null
    session = null
    outStream = null
    readerThread = null
  }
}

/**
 * Local loopback proxy (`127.0.0.1:<ephemeralPort>/<token>`) tunneling WebView WebSocket bytes
 * over Noise `NNpsk0` to `<robot_ip>:9443` (`duck-gateway` → `mediad:8443`).
 *
 * Matches Pollen's `media_proxy.rs`: authenticates to the robot BEFORE returning the local URL,
 * checks & strips the random per-session path token, and proxies opaque WebSocket bytes both ways.
 */
class PollenMediaLoopbackProxy {
  data class LocalEndpoint(val port: Int, val token: String) {
    val wsUrl: String get() = "ws://127.0.0.1:$port/$token"
  }

  private val running = AtomicBoolean(false)
  @Volatile private var serverSocket: ServerSocket? = null
  @Volatile private var remoteSocket: Socket? = null
  @Volatile private var localSocket: Socket? = null

  suspend fun open(
    host: String,
    setupCode: ParsedSetupCode,
    port: Int = PollenProtocol.GATEWAY_PORT,
    timeoutMs: Int = 8_000,
  ): Result<LocalEndpoint> = withContext(Dispatchers.IO) {
    close()
    var remote: Socket? = null
    try {
      // 1. Authenticate to duck-gateway (9443) FIRST so auth/LAN failures report immediately
      remote = Socket()
      remote.connect(InetSocketAddress(host, port), timeoutMs)
      remote.soTimeout = 10_000
      val remoteIn = DataInputStream(BufferedInputStream(remote.getInputStream()))
      val remoteOut = DataOutputStream(BufferedOutputStream(remote.outputStream))
      val sec = PollenNoise.appHandshake(remoteIn, remoteOut, setupCode.psk, setupCode.robotId)
      remote.soTimeout = 0

      // 2. Bind one-shot loopback server on 127.0.0.1:0 with 128-bit random URL token
      val srv = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
      srv.soTimeout = 20_000
      val localPort = srv.localPort
      val tokenBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
      val token = tokenBytes.joinToString("") { "%02x".format(it) }

      serverSocket = srv
      remoteSocket = remote
      running.set(true)

      Thread({
        try {
          val local = srv.accept()
          localSocket = local
          try { srv.close() } catch (_: Exception) {}
          local.soTimeout = 10_000
          val localIn = local.getInputStream()
          val localOut = local.getOutputStream()

          // Read HTTP WebSocket upgrade request and verify/strip per-session token
          val upgrade = readAndRewriteUpgrade(localIn, token)
          local.soTimeout = 0
          PollenNoise.writeRecord(remoteOut, sec.seal(upgrade))

          // Pump bidirectional encrypted <-> plaintext streams
          val up = Thread({
            val buf = ByteArray(4096)
            try {
              while (running.get()) {
                val n = localIn.read(buf)
                if (n <= 0) break
                val ct = sec.seal(buf.copyOf(n))
                PollenNoise.writeRecord(remoteOut, ct)
              }
            } catch (_: Exception) {
            } finally {
              close()
            }
          }, "pollen-media-up")

          val down = Thread({
            try {
              while (running.get()) {
                val ct = PollenNoise.readRecord(remoteIn)
                val pt = sec.open(ct)
                localOut.write(pt)
                localOut.flush()
              }
            } catch (_: Exception) {
            } finally {
              close()
            }
          }, "pollen-media-down")

          up.isDaemon = true
          down.isDaemon = true
          up.start()
          down.start()
          up.join()
          down.join()
        } catch (_: Exception) {
          close()
        }
      }, "pollen-media-accept").apply {
        isDaemon = true
        start()
      }

      Result.success(LocalEndpoint(localPort, token))
    } catch (e: CancellationException) {
      try { remote?.close() } catch (_: Exception) {}
      close()
      throw e
    } catch (e: Exception) {
      try { remote?.close() } catch (_: Exception) {}
      close()
      Result.failure(e)
    }
  }

  private fun readAndRewriteUpgrade(inp: java.io.InputStream, token: String): ByteArray {
    val buf = java.io.ByteArrayOutputStream(1024)
    val tmp = ByteArray(1024)
    while (buf.size() < 8192) {
      val n = inp.read(tmp)
      if (n <= 0) throw IOException("WebSocket-Upgrade abgebrochen")
      buf.write(tmp, 0, n)
      val arr = buf.toByteArray()
      if (containsCrlfCrlf(arr)) {
        val expected = "GET /$token HTTP/1.1\r\n".toByteArray(Charsets.US_ASCII)
        if (arr.size < expected.size || !arr.copyOfRange(0, expected.size).contentEquals(expected)) {
          throw IOException("Ungültiges lokales Media-Token")
        }
        val prefix = "GET / HTTP/1.1\r\n".toByteArray(Charsets.US_ASCII)
        return prefix + arr.copyOfRange(expected.size, arr.size)
      }
    }
    throw IOException("WebSocket-Upgrade zu groß")
  }

  private fun containsCrlfCrlf(bytes: ByteArray): Boolean {
    for (i in 0..bytes.size - 4) {
      if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
        bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()
      ) return true
    }
    return false
  }

  fun close() {
    running.set(false)
    try { serverSocket?.close() } catch (_: Exception) {}
    try { localSocket?.close() } catch (_: Exception) {}
    try { remoteSocket?.close() } catch (_: Exception) {}
    serverSocket = null
    localSocket = null
    remoteSocket = null
  }
}
