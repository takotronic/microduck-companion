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
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

data class DiscoveredDuck(
  val name: String,
  val ip: String,
  val port9444Open: Boolean,
  val port9443Open: Boolean,
  val port9446Open: Boolean,
  val source: String,
)

data class PortDiagnosticReport(
  val ip: String,
  val port9444: Boolean,
  val port9443: Boolean,
  val port9446: Boolean,
  val hintDe: String,
  val actionHint: String,
)

/**
 * Discovers Microduck robots on the local Wi-Fi network without requiring Location permission:
 * 1. mDNS / DNS-SD via [NsdManager] (`_microduck._tcp.` and `_http._tcp.`) with a short-lived
 *    [WifiManager.MulticastLock] always released in `finally`.
 * 2. Bounded parallel `/24` LAN subnet probe on TCP port `9444` using
 *    [ConnectivityManager.getLinkProperties] (32 concurrent coroutines, 300 ms timeout).
 * 3. Parallel port enrichment (`9443` media/WebRTC, `9446` optional audio bridge) & IP deduplication.
 */
class DuckLanDiscovery(private val context: Context) {

  suspend fun discoverDucks(onFound: (DiscoveredDuck) -> Unit = {}): List<DiscoveredDuck> =
    withContext(Dispatchers.IO) {
      val results = ConcurrentHashMap<String, DiscoveredDuck>()
      val emitLock = Any()

      suspend fun enrichAndRecord(
        ip: String,
        candidateName: String,
        source: String,
        known9444Open: Boolean? = null,
        requireOpenPort: Boolean = false,
      ) = coroutineScope {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty() || !isValidIpv4(cleanIp)) return@coroutineScope

        val p9444Deferred = async { known9444Open ?: isPortOpen(cleanIp, PORT_WIFI_LANE, PORT_ENRICH_TIMEOUT_MS) }
        val p9443Deferred = async { isPortOpen(cleanIp, PORT_MEDIA_GATEWAY, PORT_ENRICH_TIMEOUT_MS) }
        val p9446Deferred = async { isPortOpen(cleanIp, PORT_AUDIO_BRIDGE, PORT_ENRICH_TIMEOUT_MS) }

        val p9444 = p9444Deferred.await()
        val p9443 = p9443Deferred.await()
        val p9446 = p9446Deferred.await()

        if (requireOpenPort && !p9444 && !p9443) return@coroutineScope

        val merged = synchronized(emitLock) {
          val prev = results[cleanIp]
          val chosenName = pickPreferredName(prev?.name, candidateName, cleanIp)
          val mergedSource = mergeSources(prev?.source, source)
          val updated = DiscoveredDuck(
            name = chosenName,
            ip = cleanIp,
            port9444Open = (prev?.port9444Open == true) || p9444,
            port9443Open = (prev?.port9443Open == true) || p9443,
            port9446Open = (prev?.port9446Open == true) || p9446,
            source = mergedSource,
          )
          results[cleanIp] = updated
          if (updated != prev) updated else null
        }
        if (merged != null) {
          onFound(merged)
        }
      }

      coroutineScope {
        val mdnsJob = launch {
          runMdnsBrowse(this) { serviceName, hostIp, isMicroduckService ->
            launch {
              enrichAndRecord(
                ip = hostIp,
                candidateName = serviceName,
                source = "mDNS",
                known9444Open = null,
                requireOpenPort = !isMicroduckService,
              )
            }
          }
        }

        val subnetJob = launch {
          runSubnetProbe { hostIp ->
            launch {
              enrichAndRecord(
                ip = hostIp,
                candidateName = "Microduck ($hostIp)",
                source = "LAN",
                known9444Open = true,
                requireOpenPort = false,
              )
            }
          }
        }

        mdnsJob.join()
        subnetJob.join()
      }

      results.values.sortedWith(
        compareByDescending<DiscoveredDuck> { it.port9444Open }
          .thenByDescending { it.port9443Open }
          .thenByDescending { it.source.contains("mDNS") }
          .thenBy { it.ip },
      )
    }

  suspend fun runPortDiagnostics(
    ip: String,
    hasSetupCode: Boolean,
    lastError: String? = null,
  ): PortDiagnosticReport = withContext(Dispatchers.IO) {
    val cleanIp = ip.trim()
    if (cleanIp.isEmpty()) {
      return@withContext PortDiagnosticReport(
        ip = "",
        port9444 = false,
        port9443 = false,
        port9446 = false,
        hintDe = "Es ist noch keine WLAN-Adresse der Ente eingetragen.",
        actionHint = "Tippe auf „Ente im WLAN suchen“ oder gib die IP-Adresse manuell ein.",
      )
    }

    val (p9444, p9443, p9446) = coroutineScope {
      val d9444 = async { isPortOpen(cleanIp, PORT_WIFI_LANE, DIAGNOSTIC_TIMEOUT_MS) }
      val d9443 = async { isPortOpen(cleanIp, PORT_MEDIA_GATEWAY, DIAGNOSTIC_TIMEOUT_MS) }
      val d9446 = async { isPortOpen(cleanIp, PORT_AUDIO_BRIDGE, DIAGNOSTIC_TIMEOUT_MS) }
      Triple(d9444.await(), d9443.await(), d9446.await())
    }

    val errLower = lastError.orEmpty().lowercase()
    val localNetBlocked = errLower.contains("access_local_network") ||
      errLower.contains("eperm") ||
      errLower.contains("operation not permitted")
    val authFailed = errLower.contains("psk") ||
      errLower.contains("handshake") ||
      errLower.contains("auth") ||
      errLower.contains("tag")

    val (hintDe, actionHint) = when {
      localNetBlocked -> {
        "Android blockiert aktuell lokale WLAN-Verbindungen für Microduck." to
          "Erlaube „Lokales Netzwerk“ in den Android-App-Berechtigungen und prüfe erneut."
      }
      !p9444 && !p9443 && !p9446 -> {
        "Die Ente ($cleanIp) antwortet auf keinem Port (9444 / 9443 / 9446). Sie ist ausgeschaltet, in einem anderen WLAN oder im Router isoliert." to
          "Prüfe, ob Ente & Smartphone im selben WLAN sind (kein Gast-WLAN), und starte „Ente im WLAN suchen“."
      }
      p9444 && !hasSetupCode -> {
        "Die Ente wurde gefunden (Port 9444 offen), aber der verschlüsselte Setup-Code fehlt noch." to
          "Scanne jetzt den Setup-QR-Code („md1:...“) von der Karte oder Schachtel."
      }
      p9444 && authFailed -> {
        "Die Ente antwortet auf Port 9444, aber der verschlüsselte Handshake wurde abgelehnt." to
          "Prüfe oder scanne den Setup-Code erneut – achte darauf, dass es der Code genau dieser Ente ist."
      }
      p9444 && !p9443 -> {
        "Steuerung (9444) ist erreichbar, aber der Kamera-/WebRTC-Dienst (9443) antwortet noch nicht." to
          "Warte 10 Sekunden nach dem Einschalten oder starte die Ente kurz neu."
      }
      p9444 && p9443 && !p9446 -> {
        "Steuerung (9444) und Kamera (9443) sind startklar! Die optionale Enten-Audio-Brücke (9446) läuft noch nicht." to
          "Du kannst sofort verbinden – oder optional den 1-Klick-Audio-Assistenten starten."
      }
      p9444 && p9443 && p9446 -> {
        "Alle Dienste sind erreichbar: Steuerung (9444), Kamera (9443) und Enten-Audio-Brücke (9446)." to
          "Alles bereit – tippe auf „Verbinden“!"
      }
      else -> {
        "Unerwarteter Port-Status (9444=${yesNo(p9444)}, 9443=${yesNo(p9443)}, 9446=${yesNo(p9446)})." to
          "Prüfe die IP-Adresse per WLAN-Suche oder starte die Ente neu."
      }
    }

    PortDiagnosticReport(
      ip = cleanIp,
      port9444 = p9444,
      port9443 = p9443,
      port9446 = p9446,
      hintDe = hintDe,
      actionHint = actionHint,
    )
  }

  private suspend fun runMdnsBrowse(
    scope: CoroutineScope,
    onResolved: (serviceName: String, hostIp: String, isMicroduckService: Boolean) -> Unit,
  ) {
    val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
    val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    val multicastLock = runCatching {
      wifiManager?.createMulticastLock("microduck-nsd-discovery")?.apply {
        setReferenceCounted(true)
        acquire()
      }
    }.getOrNull()

    val activeListeners = CopyOnWriteArrayList<NsdManager.DiscoveryListener>()
    val api34Callbacks = CopyOnWriteArrayList<Any>()
    val resolveExecutor = Executor { runnable -> scope.launch { runnable.run() } }

    fun resolveServiceSafe(serviceInfo: NsdServiceInfo, isMicroduckType: Boolean) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        runCatching {
          val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
            override fun onServiceUpdated(updated: NsdServiceInfo) {
              val ipv4 = updated.hostAddresses
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
              if (!ipv4.isNullOrBlank()) {
                onResolved(updated.serviceName.ifBlank { "Microduck" }, ipv4, isMicroduckType)
              }
            }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
          }
          api34Callbacks.add(cb)
          nsdManager.registerServiceInfoCallback(serviceInfo, resolveExecutor, cb)
        }
      } else {
        @Suppress("DEPRECATION")
        runCatching {
          nsdManager.resolveService(
            serviceInfo,
            object : NsdManager.ResolveListener {
              override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
              override fun onServiceResolved(resolved: NsdServiceInfo?) {
                val hostAddr = resolved?.host
                if (hostAddr is Inet4Address && !hostAddr.isLoopbackAddress) {
                  val ipv4 = hostAddr.hostAddress
                  if (!ipv4.isNullOrBlank()) {
                    onResolved(resolved.serviceName.ifBlank { "Microduck" }, ipv4, isMicroduckType)
                  }
                }
              }
            },
          )
        }
      }
    }

    fun startBrowse(serviceType: String, isMicroduckType: Boolean) {
      val listener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(type: String?, errorCode: Int) {
          runCatching { nsdManager.stopServiceDiscovery(this) }
        }
        override fun onStopDiscoveryFailed(type: String?, errorCode: Int) {}
        override fun onDiscoveryStarted(regType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onServiceLost(service: NsdServiceInfo?) {}
        override fun onServiceFound(service: NsdServiceInfo?) {
          val info = service ?: return
          val nameLower = info.serviceName.orEmpty().lowercase()
          if (isMicroduckType || nameLower.contains("duck") || nameLower.contains("pollen")) {
            resolveServiceSafe(info, isMicroduckType)
          }
        }
      }
      runCatching {
        nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
        activeListeners.add(listener)
      }
    }

    try {
      startBrowse(SERVICE_TYPE_MICRODUCK, isMicroduckType = true)
      startBrowse(SERVICE_TYPE_HTTP, isMicroduckType = false)
      delay(MDNS_BROWSE_DURATION_MS)
    } finally {
      activeListeners.forEach { listener ->
        runCatching { nsdManager.stopServiceDiscovery(listener) }
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        api34Callbacks.forEach { cb ->
          runCatching {
            nsdManager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
          }
        }
      }
      runCatching {
        if (multicastLock?.isHeld == true) {
          multicastLock.release()
        }
      }
    }
  }

  private suspend fun runSubnetProbe(onOpenHost: (String) -> Unit) = coroutineScope {
    val localIpv4 = findLocalIpv4() ?: return@coroutineScope
    val octets = localIpv4.split('.')
    if (octets.size != 4) return@coroutineScope
    val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
    val selfOctet = octets[3].toIntOrNull() ?: -1

    val sem = Semaphore(SUBNET_CONCURRENCY)
    (1..254)
      .filter { it != selfOctet }
      .map { lastOctet ->
        async {
          sem.withPermit {
            val candidateIp = "$prefix.$lastOctet"
            if (isPortOpen(candidateIp, PORT_WIFI_LANE, SUBNET_PROBE_TIMEOUT_MS)) {
              onOpenHost(candidateIp)
            }
          }
        }
      }
      .awaitAll()
  }

  private fun findLocalIpv4(): String? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
    val active = cm.activeNetwork ?: return null
    val linkProps = cm.getLinkProperties(active) ?: return null
    val siteLocal = linkProps.linkAddresses
      .mapNotNull { it.address as? Inet4Address }
      .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
    val fallback = linkProps.linkAddresses
      .mapNotNull { it.address as? Inet4Address }
      .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
    return (siteLocal ?: fallback)?.hostAddress
  }

  private fun pickPreferredName(existing: String?, candidate: String, ip: String): String {
    val cleanCandidate = candidate.trim()
    val existingGeneric = existing.isNullOrBlank() || existing == ip || existing.startsWith("Microduck (")
    val candidateGeneric = cleanCandidate.isEmpty() || cleanCandidate == ip || cleanCandidate.startsWith("Microduck (")
    return when {
      existing.isNullOrBlank() -> cleanCandidate.ifEmpty { "Microduck ($ip)" }
      existingGeneric && !candidateGeneric -> cleanCandidate
      else -> existing
    }
  }

  private fun mergeSources(existing: String?, added: String): String {
    if (existing.isNullOrBlank() || existing == added) return added
    val parts = (existing.split('+') + added.split('+')).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    return parts.joinToString("+")
  }

  private fun yesNo(open: Boolean): String = if (open) "offen" else "zu"

  companion object {
    const val PORT_MEDIA_GATEWAY = 9443
    const val PORT_WIFI_LANE = 9444
    const val PORT_AUDIO_BRIDGE = 9446

    private const val SERVICE_TYPE_MICRODUCK = "_microduck._tcp."
    private const val SERVICE_TYPE_HTTP = "_http._tcp."
    private const val MDNS_BROWSE_DURATION_MS = 2_500L
    private const val SUBNET_CONCURRENCY = 32
    private const val SUBNET_PROBE_TIMEOUT_MS = 300
    private const val PORT_ENRICH_TIMEOUT_MS = 400
    private const val DIAGNOSTIC_TIMEOUT_MS = 900

    fun isPortOpen(ip: String, port: Int, timeoutMs: Int = 500): Boolean {
      val host = ip.trim()
      if (host.isEmpty()) return false
      return try {
        Socket().use { socket ->
          socket.connect(InetSocketAddress(host, port), timeoutMs)
          true
        }
      } catch (_: Exception) {
        false
      }
    }

    internal fun isValidIpv4(ip: String): Boolean {
      val parts = ip.split('.')
      if (parts.size != 4) return false
      return parts.all { part ->
        val n = part.toIntOrNull() ?: return@all false
        n in 0..255
      }
    }
  }
}
