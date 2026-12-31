package org.microduck.companion.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class PollenNoiseTransportTest {

  private fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

  private fun bytesToHex(bytes: ByteArray): String =
    bytes.joinToString("") { "%02x".format(it) }

  @Test
  fun x25519MatchesRfc7748Vectors() {
    // Official RFC 7748 Section 6.1 test vector 1
    val scalar1 = hexToBytes("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")
    val u1 = hexToBytes("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
    val expected1 = "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552"
    assertEquals(expected1, bytesToHex(X25519.scalarMult(scalar1, u1)))

    // Official RFC 7748 Section 6.1 Diffie-Hellman Alice/Bob vector
    val alicePriv = hexToBytes("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
    val bobPriv = hexToBytes("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
    val alicePub = X25519.publicFromPrivate(alicePriv)
    val bobPub = X25519.publicFromPrivate(bobPriv)
    assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", bytesToHex(alicePub))
    assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", bytesToHex(bobPub))
    val sharedA = X25519.scalarMult(alicePriv, bobPub)
    val sharedB = X25519.scalarMult(bobPriv, alicePub)
    assertArrayEquals(sharedA, sharedB)
    assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", bytesToHex(sharedA))
  }

  @Test
  fun setupCodeParserValidatesCanonicalAndBoxSerialPrefix() {
    val hex = "42".repeat(32)
    val plain = PollenSetupCodeParser.parse("md1:duck-ab12:$hex")
    assertNotNull(plain)
    assertEquals("duck-ab12", plain!!.robotId)
    assertEquals("md1:duck-ab12:$hex", plain.canonicalCode)
    assertEquals(32, plain.psk.size)
    assertEquals(0x42.toByte(), plain.psk[0])

    val withSerial = PollenSetupCodeParser.parse("123456789012345678:md1:duck-ab12:$hex")
    assertNotNull(withSerial)
    assertEquals("duck-ab12", withSerial!!.robotId)
    assertEquals("md1:duck-ab12:$hex", withSerial.canonicalCode)

    assertNull(PollenSetupCodeParser.parse("md1:duck-ab12:short"))
    assertNull(PollenSetupCodeParser.parse("invalid:duck-ab12:$hex"))
    assertNull(PollenSetupCodeParser.parse(""))
  }

  @Test
  fun noiseNnpsk0HandshakeProtectsTrafficAndRejectsTamperingAndWrongSecrets() {
    val key = ByteArray(32) { 0x42 }
    val (phoneStart, first) = PollenNoise.Initiator.begin(key, "robot-123")
    assertEquals(48, first.size)
    val (robotConfirm, second) = PollenNoise.Responder.respond(key, "robot-123", first)
    assertEquals(48, second.size)
    val (phoneSess, proof) = phoneStart.finish(second)
    val (robotSess, reply) = robotConfirm.verifyClientConfirm(proof)
    assertEquals("microduck robot confirmed v1", String(phoneSess.open(reply), Charsets.UTF_8))

    // Bidirectional encrypted messages
    val msg = """{"method":"robot.health"}""".toByteArray(Charsets.UTF_8)
    val ct = phoneSess.seal(msg)
    assertFalse(String(ct, Charsets.ISO_8859_1).contains("robot.health"))
    assertArrayEquals(msg, robotSess.open(ct))

    val back = """{"healthy":true}""".toByteArray(Charsets.UTF_8)
    assertArrayEquals(back, phoneSess.open(robotSess.seal(back)))

    // Wrong PSK fails immediately
    val wrongKey = ByteArray(32) { 0x43 }
    try {
      PollenNoise.Responder.respond(wrongKey, "robot-123", first)
      fail("Expected wrong PSK to fail")
    } catch (_: Exception) {
    }

    // Wrong robot_id prologue fails immediately
    try {
      PollenNoise.Responder.respond(key, "robot-999", first)
      fail("Expected wrong robot_id to fail")
    } catch (_: Exception) {
    }

    // Replay fails and permanently closes session
    try {
      robotSess.open(ct)
      fail("Expected replay to fail")
    } catch (_: Exception) {
    }
    try {
      robotSess.open(phoneSess.seal(b("next")))
      fail("Expected closed session to stay closed")
    } catch (_: Exception) {
    }

    // Tampering fails
    val (p2, f2) = PollenNoise.Initiator.begin(key, "robot-123")
    val (r2, s2) = PollenNoise.Responder.respond(key, "robot-123", f2)
    val (ps2, pr2) = p2.finish(s2)
    val (rs2, rp2) = r2.verifyClientConfirm(pr2)
    ps2.open(rp2)
    val tampered = ps2.seal(b("stop"))
    tampered[0] = (tampered[0].toInt() xor 1).toByte()
    try {
      rs2.open(tampered)
      fail("Expected tampered ciphertext to fail")
    } catch (_: Exception) {
    }
  }

  @Test
  fun wifiLaneAndMediaLoopbackProxyWorkEndToEndOverTcp() = runBlocking {
    val hex = "71".repeat(32)
    val setup = PollenSetupCodeParser.parse("md1:test-duck:$hex")!!

    // 1. Mock duck-gateway Wi-Fi RPC Lane server on ephemeral loopback port
    val laneServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val lanePort = laneServer.localPort
    val laneThread = Thread {
      laneServer.accept().use { sock ->
        val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(sock.outputStream))
        val sec = PollenNoise.robotHandshake(inp, out, setup.psk, setup.robotId)
        val reqBytes = sec.open(PollenNoise.readRecord(inp))
        val req = JSONObject(String(reqBytes, Charsets.UTF_8).trim())
        assertEquals("robot.health", req.getString("method"))
        val resp = JSONObject().apply {
          put("jsonrpc", "2.0")
          put("id", req.getLong("id"))
          put("result", JSONObject().apply {
            put("healthy", true)
            put("battery", JSONObject().put("percent", 91.5).put("volts", 8.1))
          })
        }
        PollenNoise.writeRecord(out, sec.seal((resp.toString() + "\n").toByteArray(Charsets.UTF_8)))
      }
    }
    laneThread.start()

    val client = PollenWifiLaneClient()
    val connRes = client.connect("127.0.0.1", setup, port = lanePort)
    assertTrue("Wi-Fi lane connect failed: ${connRes.exceptionOrNull()}", connRes.isSuccess)
    val healthRes = client.call("robot.health")
    assertTrue("robot.health failed: ${healthRes.exceptionOrNull()}", healthRes.isSuccess)
    val health = healthRes.getOrThrow()
    assertTrue(health.getBoolean("healthy"))
    assertEquals(91.5, health.getJSONObject("battery").getDouble("percent"), 0.01)
    client.disconnect()
    laneServer.close()
    laneThread.join(2_000)

    // 2. Mock duck-gateway Media server on ephemeral loopback port verifying token stripping + proxying
    val mediaServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val mediaPort = mediaServer.localPort
    val seenUpgrade = java.util.concurrent.atomic.AtomicReference("")
    val mediaThread = Thread {
      mediaServer.accept().use { sock ->
        val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(sock.outputStream))
        val sec = PollenNoise.robotHandshake(inp, out, setup.psk, setup.robotId)
        seenUpgrade.set(String(sec.open(PollenNoise.readRecord(inp)), Charsets.UTF_8))
        PollenNoise.writeRecord(out, sec.seal("HTTP/1.1 101 Switching Protocols\r\n\r\n".toByteArray(Charsets.UTF_8)))
      }
    }
    mediaThread.start()

    val proxy = PollenMediaLoopbackProxy()
    val openRes = proxy.open("127.0.0.1", setup, port = mediaPort)
    assertTrue("Media proxy open failed: ${openRes.exceptionOrNull()}", openRes.isSuccess)
    val ep = openRes.getOrThrow()

    Socket("127.0.0.1", ep.port).use { local ->
      local.soTimeout = 3_000
      local.getOutputStream().write("GET /${ep.token} HTTP/1.1\r\nUpgrade: websocket\r\n\r\n".toByteArray(Charsets.UTF_8))
      local.getOutputStream().flush()
      val reply = ByteArray(64)
      val n = local.getInputStream().read(reply)
      assertTrue(String(reply, 0, n, Charsets.UTF_8).startsWith("HTTP/1.1 101"))
    }
    proxy.close()
    mediaServer.close()
    mediaThread.join(2_000)

    val upgradeStr = seenUpgrade.get()
    assertTrue("Expected rewritten GET / HTTP/1.1, got: $upgradeStr", upgradeStr.startsWith("GET / HTTP/1.1\r\n"))
    assertFalse("Secret local token must be stripped before forwarding", upgradeStr.contains(ep.token))
  }

  @Test
  fun duckNoiseAudioClientStreamsMicAndSpeakerOverNoiseNnpsk0() = runBlocking {
    val hex = "99".repeat(32)
    val setup = PollenSetupCodeParser.parse("md1:audio-duck:$hex")!!

    // Test 48k -> 16k decimation and frame codec
    val pcm48k = ByteArray(1920) { i -> if (i % 2 == 1) 0x20 else 0x00 }
    val pcm16k = DuckNoiseAudioClient.decimate48kTo16k(pcm48k)
    assertEquals(640, pcm16k.size)
    assertTrue(DuckNoiseAudioClient.computeRmsNormalized(pcm16k) > 0.1f)

    // Mock duck-audio-bridge server on loopback using Noise NNpsk0
    val srv = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    val port = srv.localPort
    val receivedPlayBytes = java.util.concurrent.atomic.AtomicInteger(0)
    val srvThread = Thread {
      srv.accept().use { sock ->
        val inp = DataInputStream(BufferedInputStream(sock.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(sock.outputStream))
        val sec = PollenNoise.robotHandshake(inp, out, setup.psk, setup.robotId)
        while (true) {
          val raw = try {
            sec.open(PollenNoise.readRecord(inp))
          } catch (_: Exception) {
            break
          }
          val (type, _, payload) = DuckNoiseAudioClient.decodeFrame(raw)
          if (type == DuckNoiseAudioClient.MSG_CAPTURE_START) {
            val micFrame = DuckNoiseAudioClient.encodeFrame(DuckNoiseAudioClient.MSG_CAPTURE_PCM, pcm48k)
            PollenNoise.writeRecord(out, sec.seal(micFrame))
          } else if (type == DuckNoiseAudioClient.MSG_PLAY_PCM) {
            receivedPlayBytes.addAndGet(payload.size)
          } else if (type == DuckNoiseAudioClient.MSG_PLAY_STOP) {
            break
          }
        }
      }
    }
    srvThread.start()

    val audio = DuckNoiseAudioClient()
    assertTrue(audio.connect("127.0.0.1", setup, port = port).isSuccess)
    val gotMic = java.util.concurrent.CountDownLatch(1)
    audio.startMicCapture { chunk16k, rms ->
      if (chunk16k.size == 640 && rms > 0.1f) gotMic.countDown()
    }
    assertTrue("Expected 16 kHz decimated mic chunk from duck-audio-bridge", gotMic.await(3, java.util.concurrent.TimeUnit.SECONDS))
    audio.stopMicCapture()

    // Synthesize minimal 24 kHz mono WAV and stream to duck speaker (resampled to 48 kHz)
    val wavHeader = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray()); putInt(36 + 960); put("WAVE".toByteArray())
      put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(24000); putInt(48000); putShort(2); putShort(16)
      put("data".toByteArray()); putInt(960)
    }.array()
    val fakeWav = wavHeader + ByteArray(960) { 0x10 }
    val beakSteps = mutableListOf<Float>()
    assertTrue(audio.playWavOnDuckSpeaker(fakeWav) { beakSteps.add(it) })
    assertTrue(beakSteps.isNotEmpty() && beakSteps.last() == 0f)
    srvThread.join(2_000)
    assertEquals(1920, receivedPlayBytes.get())
    audio.disconnect()
    srv.close()
  }

  private fun b(s: String) = s.toByteArray(Charsets.UTF_8)
}
