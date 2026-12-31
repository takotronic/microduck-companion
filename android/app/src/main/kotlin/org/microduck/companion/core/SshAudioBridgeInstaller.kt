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
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import org.microduck.companion.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.Security
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference

data class SshHostFingerprint(
  val ok: Boolean,
  val host: String,
  val algorithm: String = "",
  val sha256Fingerprint: String = "",
  val errorDe: String = "",
)

data class BridgeInstallStep(
  val stepIndex: Int,
  val totalSteps: Int,
  val labelDe: String,
  val ok: Boolean = true,
)

data class BridgeInstallResult(
  val ok: Boolean,
  val messageDe: String,
  val persistent: Boolean = false,
  val keyEnrolled: Boolean = false,
  val authMethodUsed: String = "",
  val needsCustomPassword: Boolean = false,
)

/**
 * Zero-typing 1-Click SSH installer & uninstaller for the `duck-audio-bridge` static aarch64
 * binary (Noise NNpsk0 audio-only bridge on TCP 9446).
 *
 * Installs persistently into `/var/lib/microduck-audio-bridge` + `/etc/systemd/system` when
 * writable, and automatically falls back to a 100% volatile `/run` unit on read-only Yocto images.
 *
 * Security invariants:
 * - Strict SSH host key pinning (auto-pin on first contact, alert on key change unless confirmed).
 * - Automatic per-device Ed25519 keypair enrollment in Android Keystore for zero-password reuse.
 * - Always zeroes `passwordChars` and temporary UTF-8 byte buffers in `finally`.
 * - Never passes passwords via CLI arguments or logs (encrypted SSH exec stdin only).
 * - Verifies bundled asset SHA-256 against [BuildConfig.AUDIO_BRIDGE_SHA256] before upload.
 * - Verifies `--self-test` prints `SELF-TEST OK` on the target before starting the service.
 */
class SshAudioBridgeInstaller(private val context: Context) {

  suspend fun isPort22Open(ip: String, timeoutMs: Int = 1000): Boolean =
    withContext(Dispatchers.IO) {
      DuckLanDiscovery.isPortOpen(ip, SSH_PORT, timeoutMs)
    }

  /**
   * Loads the app's encrypted Ed25519 keypair from [KeystoreCredentialStore] or generates a fresh
   * OpenSSH Ed25519 keypair in RAM, persists it encrypted, and returns `(privateKeyPem, pubLine)`.
   */
  fun ensureAppEd25519Keypair(creds: KeystoreCredentialStore): Pair<ByteArray, String>? {
    val existingPriv = creds.loadSshEd25519PrivateKey()
    val existingPub = creds.loadSshEd25519PublicKey()
    if (existingPriv != null && existingPriv.isNotEmpty() && !existingPub.isNullOrBlank()) {
      return existingPriv to existingPub
    }
    existingPriv?.fill(0)

    ensureBouncyCastle()
    val jsch = JSch()
    var kp: KeyPair? = null
    val privOut = ByteArrayOutputStream()
    val pubOut = ByteArrayOutputStream()
    var pubBytes: ByteArray? = null
    return try {
      kp = KeyPair.genKeyPair(jsch, KeyPair.ED25519)
      kp.writePrivateKey(privOut)
      kp.writePublicKey(pubOut, ED25519_KEY_COMMENT)
      val privBytes = privOut.toByteArray()
      pubBytes = pubOut.toByteArray()
      val pubLine = String(pubBytes, StandardCharsets.UTF_8).trim()
      if (privBytes.isEmpty() || pubLine.isEmpty()) {
        privBytes.fill(0)
        null
      } else {
        creds.saveSshEd25519Keypair(privBytes, pubLine)
        privBytes to pubLine
      }
    } catch (_: Exception) {
      null
    } finally {
      pubBytes?.fill(0)
      runCatching { kp?.dispose() }
      runCatching { privOut.reset() }
      runCatching { pubOut.reset() }
    }
  }

  /**
   * Connects only far enough to complete SSH key exchange and capture the server's raw host key
   * SHA-256 fingerprint for TOFU pinning. Always rejects before authentication.
   */
  suspend fun fetchHostFingerprint(ip: String): SshHostFingerprint =
    withContext(Dispatchers.IO) {
      val host = ip.trim()
      if (host.isEmpty()) {
        return@withContext SshHostFingerprint(
          ok = false,
          host = "",
          errorDe = "Bitte zuerst die WLAN-IP der Ente angeben.",
        )
      }
      ensureBouncyCastle()

      val capturedKey = AtomicReference<ByteArray?>(null)
      val jsch = JSch()
      val probeRepo = object : HostKeyRepository {
        override fun check(h: String?, key: ByteArray?): Int {
          if (key != null && key.isNotEmpty()) {
            capturedKey.compareAndSet(null, key.copyOf())
          }
          // Always return NOT_INCLUDED with StrictHostKeyChecking=yes so JSch aborts
          // immediately after key exchange and NEVER authenticates or silently trusts.
          return HostKeyRepository.NOT_INCLUDED
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) {}
        override fun remove(h: String?, type: String?) {}
        override fun remove(h: String?, type: String?, key: ByteArray?) {}
        override fun getKnownHostsRepositoryID(): String = "tofu-probe"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(h: String?, type: String?): Array<HostKey> = emptyArray()
      }

      var session: Session? = null
      try {
        session = jsch.getSession("probe", host, SSH_PORT).apply {
          setHostKeyRepository(probeRepo)
          setConfig("StrictHostKeyChecking", "yes")
          setConfig("PreferredAuthentications", "none")
          timeout = CONNECT_TIMEOUT_MS
        }
        runCatching { session.connect(CONNECT_TIMEOUT_MS) }
      } catch (e: Exception) {
        if (capturedKey.get() == null) {
          return@withContext SshHostFingerprint(
            ok = false,
            host = host,
            errorDe = "SSH-Verbindung zu $host:22 fehlgeschlagen: ${e.message ?: "keine Antwort"}",
          )
        }
      } finally {
        runCatching { session?.disconnect() }
      }

      val keyBytes = capturedKey.get()
      if (keyBytes == null) {
        SshHostFingerprint(
          ok = false,
          host = host,
          errorDe = "Kein SSH-Schlüssel von $host:22 erhalten. Ist RESET (5 Sek.) aktiv?",
        )
      } else {
        SshHostFingerprint(
          ok = true,
          host = host,
          algorithm = parseKeyAlgorithmFromWire(keyBytes),
          sha256Fingerprint = computeOpenSshSha256Fingerprint(keyBytes),
        )
      }
    }

  /**
   * Zero-typing automatic bridge installer:
   * - Auto-fetches & auto-pins host key (alerts if pinned key changed unless [allowFingerprintUpdate]).
   * - Cascades auth: enrolled Ed25519 key -> optional custom password -> factory `microduck/microduck` -> `pollen/pollen`.
   * - Enrolls Ed25519 public key into `~/.ssh/authorized_keys` after password login (non-fatal).
   * - Installs persistently to `/var/lib` + `/etc/systemd/system` if writable, else volatile `/run`.
   */
  suspend fun installBridgeAuto(
    ip: String,
    creds: KeystoreCredentialStore?,
    customUsername: String = "",
    customPasswordChars: CharArray = CharArray(0),
    expectedFingerprint: String = "",
    allowFingerprintUpdate: Boolean = false,
    onProgress: (BridgeInstallStep) -> Unit,
  ): BridgeInstallResult = withContext(Dispatchers.IO) {
    val host = ip.trim()
    val desiredUser = customUsername.trim().ifBlank { DEFAULT_SSH_USER }
    var authSession: AutoAuthSession? = null

    try {
      if (host.isEmpty() || !isSafeUsername(desiredUser)) {
        return@withContext BridgeInstallResult(
          ok = false,
          messageDe = "Ungültige IP-Adresse oder ungültiger SSH-Benutzername.",
        )
      }

      // Step 1/6: Verify bundled aarch64 audio-bridge binary & SHA-256
      onProgress(BridgeInstallStep(1, TOTAL_INSTALL_STEPS, "Prüfe eingebettete Audio-Brücke (SHA-256) …"))
      val binaryBytes = loadAndVerifyBundledAsset()
        ?: return@withContext failAutoStep(
          onProgress,
          1,
          "Audio-Brücke ist in diesem Build nicht eingebettet oder SHA-256 stimmt nicht.",
        )
      onProgress(
        BridgeInstallStep(
          1,
          TOTAL_INSTALL_STEPS,
          "Audio-Brücke geprüft (${binaryBytes.size / 1024} KB · SHA-256 OK)",
          ok = true,
        ),
      )

      // Step 2/6: Resolve & verify pinned SSH host key, then authenticate via automatic cascade
      onProgress(BridgeInstallStep(2, TOTAL_INSTALL_STEPS, "Prüfe SSH-Schlüssel & melde automatisch an …"))
      val (fpOk, pinnedFp, fpErr) = resolveAndVerifyPinnedFingerprint(
        host = host,
        creds = creds,
        expectedFingerprint = expectedFingerprint,
        allowFingerprintUpdate = allowFingerprintUpdate,
      )
      if (!fpOk) {
        return@withContext failAutoStep(onProgress, 2, fpErr)
      }

      authSession = authenticateCascade(
        host = host,
        pinnedFp = pinnedFp,
        creds = creds,
        customUsername = desiredUser,
        customPasswordChars = customPasswordChars,
      )
      if (authSession == null) {
        val msg = "Automatische Anmeldung fehlgeschlagen – falls du das SSH-Passwort deiner Ente geändert hast, gib es kurz unter „Erweitert“ ein."
        onProgress(BridgeInstallStep(2, TOTAL_INSTALL_STEPS, msg, ok = false))
        return@withContext BridgeInstallResult(
          ok = false,
          messageDe = msg,
          needsCustomPassword = true,
        )
      }

      val session = authSession.session
      var keyEnrolled = authSession.usedKeyAuth
      if (!authSession.usedKeyAuth && creds != null) {
        keyEnrolled = tryEnrollEd25519Key(session, creds)
      }
      onProgress(
        BridgeInstallStep(
          2,
          TOTAL_INSTALL_STEPS,
          "SSH verbunden (${authSession.authMethod}${if (keyEnrolled) " · Schlüssel hinterlegt" else ""})",
          ok = true,
        ),
      )

      // Step 3/6: Upload binary via SFTP to /tmp/duck-audio-bridge.new
      onProgress(BridgeInstallStep(3, TOTAL_INSTALL_STEPS, "Lade Audio-Brücke per SFTP nach /tmp hoch …"))
      uploadViaSftp(session, binaryBytes, REMOTE_TMP_BIN)
      onProgress(BridgeInstallStep(3, TOTAL_INSTALL_STEPS, "Upload nach /tmp abgeschlossen", ok = true))

      // Step 4/6: Run cryptographic --self-test on target before activating
      onProgress(BridgeInstallStep(4, TOTAL_INSTALL_STEPS, "Führe Krypto-Selbsttest auf der Ente aus …"))
      val selfTestRes = execCommand(
        session = session,
        command = "chmod 0755 $REMOTE_TMP_BIN && $REMOTE_TMP_BIN --self-test",
        sudoPasswordBytes = null,
      )
      if (selfTestRes.exitCode != 0 || !selfTestRes.stdout.contains("SELF-TEST OK")) {
        runCatching { execCommand(session, "rm -f $REMOTE_TMP_BIN $REMOTE_TMP_UNIT", null) }
        return@withContext failAutoStep(
          onProgress,
          4,
          "Selbsttest fehlgeschlagen (Exit ${selfTestRes.exitCode}): ${selfTestRes.combinedSummary()}",
        )
      }
      onProgress(BridgeInstallStep(4, TOTAL_INSTALL_STEPS, "Krypto-Selbsttest bestanden (SELF-TEST OK)", ok = true))

      // Step 5/6: Persistent-first installation (/var/lib + /etc/systemd/system) with safe /run fallback
      onProgress(BridgeInstallStep(5, TOTAL_INSTALL_STEPS, "Richte Audio-Brücke als Systemdienst ein …"))
      val probeWritableCmd =
        "touch /etc/systemd/system/.microduck-write-probe && " +
          "rm -f /etc/systemd/system/.microduck-write-probe && " +
          "mkdir -p $REMOTE_PERSIST_DIR && " +
          "touch $REMOTE_PERSIST_DIR/.wtest && " +
          "rm -f $REMOTE_PERSIST_DIR/.wtest"
      val writableRes = execSudo(session, probeWritableCmd, authSession.passwordBytes)
      val etcWritable = writableRes.exitCode == 0

      val persistent: Boolean
      if (etcWritable) {
        val persistUnit = buildSystemdUnit(REMOTE_PERSIST_BIN, REMOTE_PERSIST_DIR)
        uploadViaSftp(session, persistUnit.toByteArray(StandardCharsets.UTF_8), REMOTE_TMP_UNIT)
        val activatePersistCmd =
          "install -d -m 0755 $REMOTE_PERSIST_DIR && " +
            "install -m 0755 $REMOTE_TMP_BIN $REMOTE_PERSIST_BIN && " +
            "install -m 0644 $REMOTE_TMP_UNIT $REMOTE_PERSIST_UNIT && " +
            "rm -f $REMOTE_TMP_BIN $REMOTE_TMP_UNIT $REMOTE_RUN_UNIT && " +
            "systemctl daemon-reload && " +
            "systemctl enable --now $SERVICE_NAME && " +
            "systemctl restart $SERVICE_NAME"
        val activateRes = execSudo(session, activatePersistCmd, authSession.passwordBytes)
        if (activateRes.exitCode != 0) {
          runCatching { execCommand(session, "rm -f $REMOTE_TMP_BIN $REMOTE_TMP_UNIT", null) }
          return@withContext failAutoStep(
            onProgress,
            5,
            "Dauerhafter Dienst konnte nicht gestartet werden (Exit ${activateRes.exitCode}): ${activateRes.combinedSummary()}",
          )
        }
        persistent = true
        onProgress(
          BridgeInstallStep(
            5,
            TOTAL_INSTALL_STEPS,
            "Dauerhaft installiert (/var/lib + systemd enabled)",
            ok = true,
          ),
        )
      } else {
        val runUnit = buildSystemdUnit(REMOTE_RUN_BIN, REMOTE_RUN_DIR)
        uploadViaSftp(session, runUnit.toByteArray(StandardCharsets.UTF_8), REMOTE_TMP_UNIT)
        val activateRunCmd =
          "install -d -m 0755 $REMOTE_RUN_DIR && " +
            "install -m 0755 $REMOTE_TMP_BIN $REMOTE_RUN_BIN && " +
            "install -m 0644 $REMOTE_TMP_UNIT $REMOTE_RUN_UNIT && " +
            "(install -d -m 0755 $REMOTE_PERSIST_DIR && install -m 0755 $REMOTE_TMP_BIN $REMOTE_PERSIST_BIN || true) && " +
            "rm -f $REMOTE_TMP_BIN $REMOTE_TMP_UNIT && " +
            "systemctl daemon-reload && " +
            "systemctl restart $SERVICE_NAME"
        val activateRes = execSudo(session, activateRunCmd, authSession.passwordBytes)
        if (activateRes.exitCode != 0) {
          runCatching { execCommand(session, "rm -f $REMOTE_TMP_BIN $REMOTE_TMP_UNIT", null) }
          return@withContext failAutoStep(
            onProgress,
            5,
            "Flüchtiger /run-Dienst konnte nicht gestartet werden (Exit ${activateRes.exitCode}): ${activateRes.combinedSummary()}",
          )
        }
        persistent = false
        onProgress(
          BridgeInstallStep(
            5,
            TOTAL_INSTALL_STEPS,
            "Flüchtig im RAM (/run) gestartet (Read-Only-Image)",
            ok = true,
          ),
        )
      }

      // Step 6/6: Verify TCP 9446 opens
      onProgress(BridgeInstallStep(6, TOTAL_INSTALL_STEPS, "Prüfe Port 9446 auf der Ente …"))
      val portReady = waitForPortState(host, DuckLanDiscovery.PORT_AUDIO_BRIDGE, wantOpen = true, timeoutMs = 6_000L)
      if (!portReady) {
        val diag = runCatching {
          execCommand(
            session = session,
            command = "systemctl is-active $SERVICE_NAME 2>&1 || true; journalctl -u $SERVICE_NAME -n 5 --no-pager 2>&1 || true",
            sudoPasswordBytes = null,
          ).combinedSummary()
        }.getOrDefault("keine Journal-Ausgabe")
        return@withContext failAutoStep(
          onProgress,
          6,
          "Dienst gestartet, aber Port 9446 antwortet nach 6 s nicht. Status: $diag",
        )
      }

      onProgress(BridgeInstallStep(6, TOTAL_INSTALL_STEPS, "Port 9446 offen – Enten-Audio bereit!", ok = true))
      val modeNote = if (persistent) {
        "dauerhaft über Neustarts aktiv"
      } else {
        "flüchtig in /run (nach Neustart 1-Klick-Wiederherstellung)"
      }
      BridgeInstallResult(
        ok = true,
        messageDe = "Enten-Audio-Brücke läuft auf $host:9446 ($modeNote).",
        persistent = persistent,
        keyEnrolled = keyEnrolled,
        authMethodUsed = authSession.authMethod,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BridgeInstallResult(
        ok = false,
        messageDe = "Installation abgebrochen: ${e.message ?: e.javaClass.simpleName}",
      )
    } finally {
      customPasswordChars.fill('\u0000')
      authSession?.closeAndZero()
    }
  }

  /**
   * Zero-typing automatic uninstaller: uses the same pinned host key + auth cascade and removes
   * BOTH persistent (`/etc/systemd/system` + `/var/lib`) and volatile (`/run`) installations.
   */
  suspend fun uninstallBridgeAuto(
    ip: String,
    creds: KeystoreCredentialStore?,
    customUsername: String = "",
    customPasswordChars: CharArray = CharArray(0),
    expectedFingerprint: String = "",
    allowFingerprintUpdate: Boolean = false,
  ): BridgeInstallResult = withContext(Dispatchers.IO) {
    val host = ip.trim()
    val desiredUser = customUsername.trim().ifBlank { DEFAULT_SSH_USER }
    var authSession: AutoAuthSession? = null

    try {
      if (host.isEmpty() || !isSafeUsername(desiredUser)) {
        return@withContext BridgeInstallResult(
          ok = false,
          messageDe = "Ungültige IP-Adresse oder ungültiger SSH-Benutzername.",
        )
      }

      val (fpOk, pinnedFp, fpErr) = resolveAndVerifyPinnedFingerprint(
        host = host,
        creds = creds,
        expectedFingerprint = expectedFingerprint,
        allowFingerprintUpdate = allowFingerprintUpdate,
      )
      if (!fpOk) {
        return@withContext BridgeInstallResult(ok = false, messageDe = fpErr)
      }

      authSession = authenticateCascade(
        host = host,
        pinnedFp = pinnedFp,
        creds = creds,
        customUsername = desiredUser,
        customPasswordChars = customPasswordChars,
      )
      if (authSession == null) {
        return@withContext BridgeInstallResult(
          ok = false,
          messageDe = "Automatische Anmeldung zum Entfernen fehlgeschlagen – gib ggf. dein SSH-Passwort unter „Erweitert“ ein.",
          needsCustomPassword = true,
        )
      }

      val removeCmd =
        "systemctl disable --now $SERVICE_NAME 2>/dev/null || true; " +
          "systemctl stop $SERVICE_NAME 2>/dev/null || true; " +
          "rm -rf $REMOTE_PERSIST_UNIT $REMOTE_PERSIST_DIR $REMOTE_RUN_UNIT $REMOTE_RUN_DIR $REMOTE_TMP_BIN $REMOTE_TMP_UNIT; " +
          "systemctl daemon-reload"
      val res = execSudo(authSession.session, removeCmd, authSession.passwordBytes)
      if (res.exitCode != 0) {
        return@withContext BridgeInstallResult(
          ok = false,
          messageDe = "Entfernung fehlgeschlagen (Exit ${res.exitCode}): ${res.combinedSummary()}",
        )
      }

      val closed = waitForPortState(host, DuckLanDiscovery.PORT_AUDIO_BRIDGE, wantOpen = false, timeoutMs = 5_000L)
      if (closed) {
        BridgeInstallResult(
          ok = true,
          messageDe = "Enten-Audio-Brücke rückstandsfrei entfernt (Port 9446 geschlossen).",
          authMethodUsed = authSession.authMethod,
        )
      } else {
        BridgeInstallResult(
          ok = false,
          messageDe = "Dienst gestoppt, aber Port 9446 war nach 5 s noch nicht geschlossen.",
          authMethodUsed = authSession.authMethod,
        )
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      BridgeInstallResult(
        ok = false,
        messageDe = "Entfernung abgebrochen: ${e.message ?: e.javaClass.simpleName}",
      )
    } finally {
      customPasswordChars.fill('\u0000')
      authSession?.closeAndZero()
    }
  }

  /** Legacy explicit-credential entrypoint preserved for backwards compatibility. */
  suspend fun installBridge(
    ip: String,
    username: String,
    passwordChars: CharArray,
    expectedFingerprint: String,
    onProgress: (BridgeInstallStep) -> Unit,
  ): Pair<Boolean, String> {
    if (expectedFingerprint.trim().startsWith("SHA256:").not()) {
      passwordChars.fill('\u0000')
      return false to "Fehlender TOFU-Fingerabdruck. Bitte zuerst den SSH-Schlüssel prüfen."
    }
    if (passwordChars.isEmpty()) {
      return false to "Bitte das temporäre SSH-Passwort eingeben."
    }
    val res = installBridgeAuto(
      ip = ip,
      creds = null,
      customUsername = username,
      customPasswordChars = passwordChars,
      expectedFingerprint = expectedFingerprint,
      allowFingerprintUpdate = false,
      onProgress = onProgress,
    )
    return res.ok to res.messageDe
  }

  /** Legacy explicit-credential uninstall entrypoint preserved for backwards compatibility. */
  suspend fun uninstallBridge(
    ip: String,
    username: String,
    passwordChars: CharArray,
    expectedFingerprint: String,
  ): Pair<Boolean, String> {
    if (expectedFingerprint.trim().startsWith("SHA256:").not()) {
      passwordChars.fill('\u0000')
      return false to "Fehlender TOFU-Fingerabdruck."
    }
    if (passwordChars.isEmpty()) {
      return false to "Bitte das temporäre SSH-Passwort für die Entfernung eingeben."
    }
    val res = uninstallBridgeAuto(
      ip = ip,
      creds = null,
      customUsername = username,
      customPasswordChars = passwordChars,
      expectedFingerprint = expectedFingerprint,
      allowFingerprintUpdate = false,
    )
    return res.ok to res.messageDe
  }

  private suspend fun resolveAndVerifyPinnedFingerprint(
    host: String,
    creds: KeystoreCredentialStore?,
    expectedFingerprint: String,
    allowFingerprintUpdate: Boolean,
  ): Triple<Boolean, String, String> {
    var actualFp = expectedFingerprint.trim()
    if (actualFp.isEmpty()) {
      val fetched = fetchHostFingerprint(host)
      if (!fetched.ok) {
        return Triple(false, "", fetched.errorDe)
      }
      actualFp = fetched.sha256Fingerprint
    }
    if (!actualFp.startsWith("SHA256:")) {
      return Triple(false, "", "Ungültiger SSH-Fingerabdruck von $host:22.")
    }

    val pinned = creds?.loadPinnedSshHostKey(host)
    if (pinned == null) {
      creds?.savePinnedSshHostKey(host, actualFp)
      return Triple(true, actualFp, "")
    }
    val matches = MessageDigest.isEqual(
      pinned.toByteArray(StandardCharsets.UTF_8),
      actualFp.toByteArray(StandardCharsets.UTF_8),
    )
    if (matches) {
      return Triple(true, pinned, "")
    }
    if (allowFingerprintUpdate) {
      creds.savePinnedSshHostKey(host, actualFp)
      return Triple(true, actualFp, "")
    }
    return Triple(
      false,
      "",
      "SSH-Schlüssel der Ente hat sich geändert (z. B. nach Firmware-Update). Bitte bestätige „Neuen Schlüssel übernehmen“.",
    )
  }

  private data class AutoAuthSession(
    val session: Session,
    val username: String,
    val passwordBytes: ByteArray?,
    val authMethod: String,
    val usedKeyAuth: Boolean,
  ) {
    fun closeAndZero() {
      passwordBytes?.fill(0)
      runCatching { session.disconnect() }
    }
  }

  private fun authenticateCascade(
    host: String,
    pinnedFp: String,
    creds: KeystoreCredentialStore?,
    customUsername: String,
    customPasswordChars: CharArray,
  ): AutoAuthSession? {
    val primaryUser = customUsername.trim().ifBlank { DEFAULT_SSH_USER }

    // 1. Enrolled Ed25519 keypair from Keystore
    if (creds != null) {
      val privKey = creds.loadSshEd25519PrivateKey()
      val pubKeyStr = creds.loadSshEd25519PublicKey()
      if (privKey != null && privKey.isNotEmpty()) {
        val pubBytes = pubKeyStr?.toByteArray(StandardCharsets.UTF_8)
        try {
          val keyUsers = linkedSetOf(primaryUser, DEFAULT_SSH_USER)
          for (u in keyUsers) {
            if (!isSafeUsername(u)) continue
            val s = runCatching {
              openPinnedSessionWithKey(host, u, privKey, pubBytes, pinnedFp)
            }.getOrNull()
            if (s != null) {
              return AutoAuthSession(
                session = s,
                username = u,
                passwordBytes = null,
                authMethod = "Ed25519-Schlüssel ($u)",
                usedKeyAuth = true,
              )
            }
          }
        } finally {
          privKey.fill(0)
          pubBytes?.fill(0)
        }
      }
    }

    // 2. Optional custom password provided by user
    if (customPasswordChars.isNotEmpty()) {
      val pwBytes = charsToUtf8Bytes(customPasswordChars)
      val s = runCatching {
        openPinnedSession(host, primaryUser, pwBytes, pinnedFp)
      }.getOrNull()
      if (s != null) {
        return AutoAuthSession(
          session = s,
          username = primaryUser,
          passwordBytes = pwBytes,
          authMethod = "Benutzerpasswort ($primaryUser)",
          usedKeyAuth = false,
        )
      }
      pwBytes.fill(0)
    }

    // 3. Factory default microduck / microduck
    run {
      val defaultPw = DEFAULT_SSH_PASS.toByteArray(StandardCharsets.UTF_8)
      val s = runCatching {
        openPinnedSession(host, DEFAULT_SSH_USER, defaultPw, pinnedFp)
      }.getOrNull()
      if (s != null) {
        return AutoAuthSession(
          session = s,
          username = DEFAULT_SSH_USER,
          passwordBytes = defaultPw,
          authMethod = "Standardzugang ($DEFAULT_SSH_USER)",
          usedKeyAuth = false,
        )
      }
      defaultPw.fill(0)
    }

    // 4. Fallback pollen / pollen
    run {
      val fallbackPw = FALLBACK_SSH_PASS.toByteArray(StandardCharsets.UTF_8)
      val s = runCatching {
        openPinnedSession(host, FALLBACK_SSH_USER, fallbackPw, pinnedFp)
      }.getOrNull()
      if (s != null) {
        return AutoAuthSession(
          session = s,
          username = FALLBACK_SSH_USER,
          passwordBytes = fallbackPw,
          authMethod = "Fallback ($FALLBACK_SSH_USER)",
          usedKeyAuth = false,
        )
      }
      fallbackPw.fill(0)
    }

    return null
  }

  private fun tryEnrollEd25519Key(session: Session, creds: KeystoreCredentialStore): Boolean {
    val pair = ensureAppEd25519Keypair(creds) ?: return false
    val (privBytes, pubLine) = pair
    privBytes.fill(0)
    val cleanPub = pubLine.trim()
    if (cleanPub.isEmpty() || cleanPub.contains('\n') || cleanPub.contains('\r') || cleanPub.contains('\'')) {
      return false
    }
    val cmd =
      "mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && chmod 600 ~/.ssh/authorized_keys && " +
        "(grep -qxF '$cleanPub' ~/.ssh/authorized_keys || printf '%s\\n' '$cleanPub' >> ~/.ssh/authorized_keys)"
    val res = runCatching { execCommand(session, cmd, sudoPasswordBytes = null) }.getOrNull()
    return res?.exitCode == 0
  }

  private fun execSudo(
    session: Session,
    innerShCommand: String,
    sudoPasswordBytes: ByteArray?,
  ): ExecResult {
    // First try passwordless sudo (works with Ed25519 key auth & NOPASSWD sudoers)
    val noPassRes = execCommand(
      session = session,
      command = "sudo -n sh -eu -c '$innerShCommand'",
      sudoPasswordBytes = null,
    )
    if (noPassRes.exitCode == 0 || sudoPasswordBytes == null) {
      return noPassRes
    }
    return execCommand(
      session = session,
      command = "sudo -S -p \"\" sh -eu -c '$innerShCommand'",
      sudoPasswordBytes = sudoPasswordBytes,
    )
  }

  private fun failAutoStep(
    onProgress: (BridgeInstallStep) -> Unit,
    step: Int,
    messageDe: String,
  ): BridgeInstallResult {
    onProgress(BridgeInstallStep(step, TOTAL_INSTALL_STEPS, messageDe, ok = false))
    return BridgeInstallResult(ok = false, messageDe = messageDe)
  }

  private fun loadAndVerifyBundledAsset(): ByteArray? {
    val bytes = runCatching {
      context.assets.open(ASSET_NAME).use { it.readBytes() }
    }.getOrNull() ?: return null
    if (bytes.isEmpty()) return null

    val expectedSha = BuildConfig.AUDIO_BRIDGE_SHA256.trim().lowercase()
    if (expectedSha.isNotEmpty()) {
      val actualSha = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
      if (!MessageDigest.isEqual(
          actualSha.toByteArray(StandardCharsets.US_ASCII),
          expectedSha.toByteArray(StandardCharsets.US_ASCII),
        )
      ) {
        return null
      }
    }
    return bytes
  }

  private fun createPinningRepo(expectedFingerprint: String): HostKeyRepository {
    val expectedBytes = expectedFingerprint.toByteArray(StandardCharsets.UTF_8)
    return object : HostKeyRepository {
      override fun check(h: String?, key: ByteArray?): Int {
        if (key == null || key.isEmpty()) return HostKeyRepository.NOT_INCLUDED
        val actualFp = computeOpenSshSha256Fingerprint(key).toByteArray(StandardCharsets.UTF_8)
        return if (MessageDigest.isEqual(actualFp, expectedBytes)) {
          HostKeyRepository.OK
        } else {
          HostKeyRepository.CHANGED
        }
      }

      override fun add(hostkey: HostKey?, ui: UserInfo?) {}
      override fun remove(h: String?, type: String?) {}
      override fun remove(h: String?, type: String?, key: ByteArray?) {}
      override fun getKnownHostsRepositoryID(): String = "tofu-pinned"
      override fun getHostKey(): Array<HostKey> = emptyArray()
      override fun getHostKey(h: String?, type: String?): Array<HostKey> = emptyArray()
    }
  }

  private fun openPinnedSessionWithKey(
    host: String,
    user: String,
    privateKeyPem: ByteArray,
    publicKeyBytes: ByteArray?,
    expectedFingerprint: String,
  ): Session {
    ensureBouncyCastle()
    val jsch = JSch()
    jsch.addIdentity(ED25519_KEY_COMMENT, privateKeyPem.copyOf(), publicKeyBytes?.copyOf(), null)
    val session = jsch.getSession(user, host, SSH_PORT)
    session.setHostKeyRepository(createPinningRepo(expectedFingerprint))
    session.setConfig("StrictHostKeyChecking", "yes")
    session.setConfig("PreferredAuthentications", "publickey")
    session.timeout = IO_TIMEOUT_MS
    session.connect(CONNECT_TIMEOUT_MS)
    return session
  }

  private fun openPinnedSession(
    host: String,
    user: String,
    passwordBytes: ByteArray,
    expectedFingerprint: String,
  ): Session {
    ensureBouncyCastle()
    val jsch = JSch()
    val session = jsch.getSession(user, host, SSH_PORT)
    session.setHostKeyRepository(createPinningRepo(expectedFingerprint))
    session.setPassword(passwordBytes)
    session.setConfig("StrictHostKeyChecking", "yes")
    session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
    session.timeout = IO_TIMEOUT_MS
    session.connect(CONNECT_TIMEOUT_MS)
    return session
  }

  private fun uploadViaSftp(session: Session, data: ByteArray, remotePath: String) {
    val channel = session.openChannel("sftp") as ChannelSftp
    try {
      channel.connect(CONNECT_TIMEOUT_MS)
      channel.put(ByteArrayInputStream(data), remotePath, ChannelSftp.OVERWRITE)
    } finally {
      runCatching { channel.disconnect() }
    }
  }

  private data class ExecResult(val exitCode: Int, val stdout: String, val stderr: String) {
    fun combinedSummary(): String {
      val text = (stderr.ifBlank { stdout }).trim().replace("\r\n", "\n")
      return if (text.length > 220) text.take(220) + "…" else text.ifEmpty { "keine Ausgabe" }
    }
  }

  private fun execCommand(
    session: Session,
    command: String,
    sudoPasswordBytes: ByteArray?,
    timeoutMs: Long = IO_TIMEOUT_MS.toLong(),
  ): ExecResult {
    val channel = session.openChannel("exec") as ChannelExec
    val stdoutBuf = ByteArrayOutputStream()
    val stderrBuf = ByteArrayOutputStream()
    var stdinPayload: ByteArray? = null
    val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(1_000L)
    try {
      channel.setCommand(command)
      channel.setErrStream(stderrBuf)
      val stdoutStream = channel.inputStream
      val stdinStream = if (sudoPasswordBytes != null) channel.outputStream else null
      channel.connect(CONNECT_TIMEOUT_MS)

      if (sudoPasswordBytes != null && stdinStream != null) {
        stdinPayload = ByteArray(sudoPasswordBytes.size + 1)
        System.arraycopy(sudoPasswordBytes, 0, stdinPayload, 0, sudoPasswordBytes.size)
        stdinPayload[sudoPasswordBytes.size] = '\n'.code.toByte()
        stdinStream.write(stdinPayload)
        stdinStream.flush()
        stdinStream.close()
      }

      val tmp = ByteArray(4096)
      while (true) {
        while (stdoutStream.available() > 0) {
          val n = stdoutStream.read(tmp)
          if (n < 0) break
          stdoutBuf.write(tmp, 0, n)
        }
        if (channel.isClosed) {
          if (stdoutStream.available() > 0) continue
          break
        }
        if (System.currentTimeMillis() > deadline) {
          throw IOException("SSH-Befehl Zeitüberschreitung nach ${timeoutMs} ms")
        }
        Thread.sleep(40)
      }

      return ExecResult(
        exitCode = channel.exitStatus,
        stdout = stdoutBuf.toString(StandardCharsets.UTF_8.name()),
        stderr = stderrBuf.toString(StandardCharsets.UTF_8.name()),
      )
    } finally {
      stdinPayload?.fill(0)
      runCatching { channel.disconnect() }
    }
  }

  private suspend fun waitForPortState(
    host: String,
    port: Int,
    wantOpen: Boolean,
    timeoutMs: Long,
  ): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
      val open = DuckLanDiscovery.isPortOpen(host, port, 400)
      if (open == wantOpen) return true
      delay(350L)
    }
    return DuckLanDiscovery.isPortOpen(host, port, 400) == wantOpen
  }

  companion object {
    const val SSH_PORT = 22
    const val TOTAL_INSTALL_STEPS = 6
    const val ASSET_NAME = "duck-audio-bridge-aarch64"
    const val DEFAULT_SSH_USER = "microduck"
    const val DEFAULT_SSH_PASS = "microduck"
    const val FALLBACK_SSH_USER = "pollen"
    const val FALLBACK_SSH_PASS = "pollen"

    private const val ED25519_KEY_COMMENT = "microduck-companion-android"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val IO_TIMEOUT_MS = 20_000
    private const val REMOTE_TMP_BIN = "/tmp/duck-audio-bridge.new"
    private const val REMOTE_TMP_UNIT = "/tmp/microduck-audio-bridge.service.new"
    private const val REMOTE_PERSIST_DIR = "/var/lib/microduck-audio-bridge"
    private const val REMOTE_PERSIST_BIN = "/var/lib/microduck-audio-bridge/duck-audio-bridge"
    private const val REMOTE_PERSIST_UNIT = "/etc/systemd/system/microduck-audio-bridge.service"
    private const val REMOTE_RUN_DIR = "/run/microduck-audio-bridge"
    private const val REMOTE_RUN_BIN = "/run/microduck-audio-bridge/duck-audio-bridge"
    private const val REMOTE_RUN_UNIT = "/run/systemd/system/microduck-audio-bridge.service"
    private const val SERVICE_NAME = "microduck-audio-bridge.service"

    internal fun buildSystemdUnit(
      binPath: String,
      binDir: String,
      port: Int = 9446,
    ): String {
      val modeLabel = if (binPath.startsWith("/run/")) "volatile /run" else "persistent"
      return """
        [Unit]
        Description=Microduck Audio-Only Noise NNpsk0 LAN Bridge ($modeLabel)
        After=network-online.target sound.target
        Wants=network-online.target

        [Service]
        Type=simple
        User=microduck
        Group=audio
        ImportCredential=ble-psk
        Environment=DUCK_AUDIO_BIND=0.0.0.0:$port
        ExecStart=$binPath
        Restart=on-failure
        RestartSec=3
        NoNewPrivileges=true
        ProtectSystem=strict
        ProtectHome=true
        PrivateTmp=true
        ReadOnlyPaths=$binDir

        [Install]
        WantedBy=multi-user.target
      """.trimIndent() + "\n"
    }

    val SYSTEMD_UNIT_CONTENT: String = buildSystemdUnit(REMOTE_RUN_BIN, REMOTE_RUN_DIR)

    private val SAFE_USERNAME_REGEX = Regex("^[a-zA-Z0-9._-]{1,64}$")

    internal fun isSafeUsername(username: String): Boolean = SAFE_USERNAME_REGEX.matches(username)

    internal fun computeOpenSshSha256Fingerprint(rawKeyBlob: ByteArray): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(rawKeyBlob)
      val b64 = Base64.getEncoder().withoutPadding().encodeToString(digest)
      return "SHA256:$b64"
    }

    internal fun parseKeyAlgorithmFromWire(rawKeyBlob: ByteArray): String {
      if (rawKeyBlob.size < 5) return "unknown"
      val len = ((rawKeyBlob[0].toInt() and 0xFF) shl 24) or
        ((rawKeyBlob[1].toInt() and 0xFF) shl 16) or
        ((rawKeyBlob[2].toInt() and 0xFF) shl 8) or
        (rawKeyBlob[3].toInt() and 0xFF)
      if (len <= 0 || len > 64 || 4 + len > rawKeyBlob.size) return "unknown"
      return String(rawKeyBlob, 4, len, StandardCharsets.US_ASCII)
    }

    private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
      val byteBuffer = StandardCharsets.UTF_8.encode(CharBuffer.wrap(chars))
      val out = ByteArray(byteBuffer.remaining())
      byteBuffer.get(out)
      if (byteBuffer.hasArray()) {
        byteBuffer.array().fill(0)
      }
      return out
    }

    private fun ensureBouncyCastle() {
      val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
      if (existing == null || existing.javaClass.name.startsWith("com.android.")) {
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
      }
    }
  }
}
