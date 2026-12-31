/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max

/**
 * Minimal key-value storage interface so core stores work identically on Android SharedPreferences
 * and in pure JVM unit tests without framework mocking.
 */
interface KeyValueStore {
  fun getString(key: String, default: String? = null): String?
  fun putString(key: String, value: String?)
  fun remove(key: String)
  fun getAllKeys(): Set<String>
  fun clear()
}

class SharedPreferencesKeyValueStore(
  context: Context,
  prefsName: String,
) : KeyValueStore {
  private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

  override fun getString(key: String, default: String?): String? = prefs.getString(key, default)

  override fun putString(key: String, value: String?) {
    val editor = prefs.edit()
    if (value == null) editor.remove(key) else editor.putString(key, value)
    editor.apply()
  }

  override fun remove(key: String) {
    prefs.edit().remove(key).apply()
  }

  override fun getAllKeys(): Set<String> = prefs.all.keys.toSet()

  override fun clear() {
    prefs.edit().clear().apply()
  }
}

class InMemoryKeyValueStore : KeyValueStore {
  private val map = ConcurrentHashMap<String, String>()

  override fun getString(key: String, default: String?): String? = map[key] ?: default

  override fun putString(key: String, value: String?) {
    if (value == null) map.remove(key) else map[key] = value
  }

  override fun remove(key: String) {
    map.remove(key)
  }

  override fun getAllKeys(): Set<String> = map.keys.toSet()

  override fun clear() {
    map.clear()
  }
}

/**
 * Thin transport abstraction over [PollenWifiLaneClient] so discovery, settings, skills, and
 * controller managers can be unit-tested deterministically against fake RPC servers.
 */
interface RobotRpcClient {
  val isConnected: Boolean
  suspend fun call(
    method: String,
    params: JSONObject? = null,
    timeoutMs: Long = 5_000L,
  ): Result<JSONObject>
}

class PollenWifiRpcAdapter(
  private val client: PollenWifiLaneClient,
) : RobotRpcClient {
  override val isConnected: Boolean
    get() = client.isConnected

  override suspend fun call(
    method: String,
    params: JSONObject?,
    timeoutMs: Long,
  ): Result<JSONObject> = client.call(method, params, timeoutMs)
}

/**
 * Multi-duck isolation helper: creates collision-free storage keys scoped strictly to one duck.
 */
internal object DuckScopeKeys {
  private val SAFE_ID = Regex("[^A-Za-z0-9._-]")

  fun normalizeDuckId(duckId: String): String {
    val clean = SAFE_ID.replace(duckId.trim(), "_")
    return if (clean.isEmpty()) "default" else clean.take(96)
  }

  fun scoped(duckId: String, suffix: String): String =
    "duck::${normalizeDuckId(duckId)}::$suffix"
}

/**
 * Profile for one physical or simulated Microduck robot.
 * Settings, installed skills, favorites, controller profiles, and sequences are strictly isolated
 * per [id].
 */
data class SavedDuckProfile(
  val id: String,
  val name: String,
  val serial: String = "",
  val ip: String = "",
  val robotId: String = "",
  val lastConnectedMs: Long = 0L,
)

/**
 * Multi-duck registry backed by SharedPreferences (`microduck_saved_ducks_v3`).
 */
class SavedDuckRegistry(
  private val store: KeyValueStore,
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_saved_ducks_v3"
    private const val KEY_PROFILES = "saved_profiles_json"
    private const val KEY_ACTIVE_ID = "active_duck_id"
  }

  fun listProfiles(): List<SavedDuckProfile> {
    val raw = store.getString(KEY_PROFILES) ?: return emptyList()
    return try {
      val arr = JSONArray(raw)
      buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val id = obj.optString("id").trim()
          if (id.isEmpty()) continue
          add(
            SavedDuckProfile(
              id = id,
              name = obj.optString("name", id),
              serial = obj.optString("serial", ""),
              ip = obj.optString("ip", ""),
              robotId = obj.optString("robotId", ""),
              lastConnectedMs = obj.optLong("lastConnectedMs", 0L),
            )
          )
        }
      }.sortedWith(compareByDescending<SavedDuckProfile> { it.lastConnectedMs }.thenBy { it.name.lowercase() })
    } catch (_: Exception) {
      emptyList()
    }
  }

  fun getProfile(duckId: String): SavedDuckProfile? =
    listProfiles().firstOrNull { it.id == duckId }

  fun saveProfile(profile: SavedDuckProfile): SavedDuckProfile {
    val cleanId = DuckScopeKeys.normalizeDuckId(profile.id)
    val sanitized = profile.copy(
      id = cleanId,
      name = profile.name.trim().ifEmpty { cleanId },
      serial = profile.serial.trim(),
      ip = profile.ip.trim(),
      robotId = profile.robotId.trim(),
    )
    val current = listProfiles().filterNot { it.id == cleanId }.toMutableList()
    current.add(sanitized)
    persist(current)
    if (getActiveDuckId() == null) {
      setActiveDuckId(cleanId)
    }
    return sanitized
  }

  fun removeProfile(duckId: String): Boolean {
    val current = listProfiles()
    val filtered = current.filterNot { it.id == duckId }
    if (filtered.size == current.size) return false
    persist(filtered)
    if (getActiveDuckId() == duckId) {
      setActiveDuckId(filtered.firstOrNull()?.id)
    }
    return true
  }

  fun getActiveDuckId(): String? = store.getString(KEY_ACTIVE_ID)?.takeIf { it.isNotBlank() }

  fun setActiveDuckId(duckId: String?) {
    if (duckId.isNullOrBlank()) {
      store.remove(KEY_ACTIVE_ID)
    } else {
      store.putString(KEY_ACTIVE_ID, DuckScopeKeys.normalizeDuckId(duckId))
    }
  }

  fun getActiveProfile(): SavedDuckProfile? {
    val active = getActiveDuckId()
    val all = listProfiles()
    return all.firstOrNull { it.id == active } ?: all.firstOrNull()
  }

  fun touchConnected(duckId: String, nowMs: Long = System.currentTimeMillis()): SavedDuckProfile? {
    val existing = getProfile(duckId) ?: return null
    val updated = existing.copy(lastConnectedMs = nowMs)
    saveProfile(updated)
    setActiveDuckId(updated.id)
    return updated
  }

  private fun persist(profiles: List<SavedDuckProfile>) {
    val arr = JSONArray()
    for (p in profiles) {
      arr.put(
        JSONObject().apply {
          put("id", p.id)
          put("name", p.name)
          put("serial", p.serial)
          put("ip", p.ip)
          put("robotId", p.robotId)
          put("lastConnectedMs", p.lastConnectedMs)
        }
      )
    }
    store.putString(KEY_PROFILES, arr.toString())
  }
}

/**
 * 7-tier deterministic control priority hierarchy (lower [rank] = higher authority).
 */
enum class ControlPriority(val rank: Int, val labelDe: String) {
  HARDWARE_SAFETY(1, "Hardware-Sicherheit"),
  EMERGENCY_STOP(2, "Not-Aus / STOPP"),
  MANUAL_USER(3, "Manuelle Steuerung"),
  EXPLICIT_SKILL(4, "Aktiver Skill"),
  ATTENTION_TRACKING(5, "Aufmerksamkeit & Blick"),
  AUTONOMOUS(6, "Autonomes Verhalten"),
  AI_AGENT(7, "KI-Begleiter"),
}

data class ArbiterSnapshot(
  val activeSource: ControlPriority?,
  val activeSinceMs: Long,
  val manualHoldUntilMs: Long,
  val emergencyStopped: Boolean,
)

/**
 * Prevents conflicting head and locomotion commands across manual control, skills, gaze tracking,
 * autonomous modes, and AI agents. Enforces a cooldown hold ([manualPreemptHoldMs]) after any
 * manual input or emergency stop so lower-priority loops cannot immediately fight the user.
 */
class ControlPriorityArbiter(
  val manualPreemptHoldMs: Long = 2_500L,
) {
  private val lock = Any()
  private var activeSource: ControlPriority? = null
  private var activeSinceMs: Long = 0L
  private var manualHoldUntilMs: Long = 0L
  private var emergencyStopped: Boolean = false

  fun canAct(source: ControlPriority, nowMs: Long = System.currentTimeMillis()): Boolean =
    synchronized(lock) {
      if (source == ControlPriority.HARDWARE_SAFETY || source == ControlPriority.EMERGENCY_STOP) {
        return true
      }
      if (emergencyStopped) {
        return false
      }
      if (nowMs < manualHoldUntilMs && source.rank > ControlPriority.MANUAL_USER.rank) {
        return false
      }
      if (activeSource == ControlPriority.MANUAL_USER && nowMs >= manualHoldUntilMs) {
        activeSource = null
      }
      val current = activeSource
      if (current != null && current != source && source.rank > current.rank) {
        return false
      }
      true
    }

  fun claim(source: ControlPriority, nowMs: Long = System.currentTimeMillis()): Boolean =
    synchronized(lock) {
      if (!canAct(source, nowMs)) return false
      when (source) {
        ControlPriority.EMERGENCY_STOP -> {
          emergencyStopped = true
          manualHoldUntilMs = max(manualHoldUntilMs, nowMs + manualPreemptHoldMs)
        }
        ControlPriority.MANUAL_USER -> {
          manualHoldUntilMs = max(manualHoldUntilMs, nowMs + manualPreemptHoldMs)
        }
        else -> Unit
      }
      activeSource = source
      activeSinceMs = nowMs
      true
    }

  fun release(source: ControlPriority) = synchronized(lock) {
    if (source == ControlPriority.EMERGENCY_STOP) {
      emergencyStopped = false
    }
    if (activeSource == source) {
      activeSource = null
    }
  }

  fun onEmergencyStop(nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
    emergencyStopped = true
    activeSource = ControlPriority.EMERGENCY_STOP
    activeSinceMs = nowMs
    manualHoldUntilMs = max(manualHoldUntilMs, nowMs + manualPreemptHoldMs)
  }

  fun clearEmergencyStop() = synchronized(lock) {
    emergencyStopped = false
    if (activeSource == ControlPriority.EMERGENCY_STOP) {
      activeSource = null
    }
  }

  fun isManualHoldActive(nowMs: Long = System.currentTimeMillis()): Boolean =
    synchronized(lock) { nowMs < manualHoldUntilMs }

  fun snapshot(): ArbiterSnapshot = synchronized(lock) {
    ArbiterSnapshot(
      activeSource = activeSource,
      activeSinceMs = activeSinceMs,
      manualHoldUntilMs = manualHoldUntilMs,
      emergencyStopped = emergencyStopped,
    )
  }
}

enum class CapabilityStatus(val labelDe: String) {
  AVAILABLE("Verfügbar"),
  MISSING_FIRMWARE("Firmware-Update nötig"),
  MISSING_MODEL("Erkennungsmodell fehlt"),
  MISSING_PERMISSION("Berechtigung fehlt"),
  DISCONNECTED("Nicht verbunden"),
  REQUIRES_SSH("Erfordert SSH / robotctl"),
}

data class DeviceCapability(
  val id: String,
  val labelDe: String,
  val status: CapabilityStatus,
  val detailDe: String = "",
  val requiredModelApi: Int? = null,
)

data class RobotCapabilitiesSnapshot(
  val firmwareVersion: String,
  val modelApi: Int,
  val connected: Boolean,
  val hasPersonDetector: Boolean,
  val hasDuckDetector: Boolean,
  val installedSkills: List<String>,
  val builtInSkills: List<String>,
  val padStatus: String,
  val mode: String,
  val volume: Int,
  val capabilities: List<DeviceCapability>,
  val discoveredAtMs: Long = System.currentTimeMillis(),
  val isSimulated: Boolean = false,
) {
  val allKnownSkills: Set<String>
    get() = (builtInSkills + installedSkills).filter { it.isNotBlank() }.toSet()
}

/**
 * Discovers real runtime capabilities of a connected Microduck via Wi-Fi RPC (`btd::lane`),
 * plus a deterministic [simulatedSnapshot] adapter for offline demos and tests.
 */
class RobotCapabilityDiscovery {
  suspend fun discover(client: PollenWifiLaneClient): RobotCapabilitiesSnapshot =
    discover(PollenWifiRpcAdapter(client))

  suspend fun discover(
    rpc: RobotRpcClient,
    nowMs: Long = System.currentTimeMillis(),
  ): RobotCapabilitiesSnapshot {
    if (!rpc.isConnected) {
      return disconnectedSnapshot(nowMs)
    }

    val sysInfo = rpc.call("system.info").getOrNull()
    val modelApiRes = rpc.call("robot.modelApi").getOrNull()
    val skillsRes = rpc.call("robot.skills").getOrNull()
    val modeRes = rpc.call("robot.mode").getOrNull()
    val volumeRes = rpc.call("robot.volume").getOrNull()
    val padRes = rpc.call("pad.status").getOrNull()
    val personDetRes = rpc.call("detector.check", JSONObject().put("target", "person")).getOrNull()
    val duckDetRes = rpc.call("detector.check", JSONObject().put("target", "duck")).getOrNull()

    val firmwareVersion = sysInfo?.optString("firmware_version")
      ?.takeIf { it.isNotBlank() }
      ?: sysInfo?.optString("version")?.takeIf { it.isNotBlank() }
      ?: sysInfo?.optString("firmware")?.takeIf { it.isNotBlank() }
      ?: "unbekannt"

    val modelApi = when {
      modelApiRes == null -> 1
      modelApiRes.has("model_api") -> modelApiRes.optInt("model_api", 1)
      modelApiRes.has("api") -> modelApiRes.optInt("api", 1)
      else -> modelApiRes.optInt("version", 1)
    }.coerceAtLeast(1)

    val (builtInSkills, installedSkills) = parseSkillsResponse(skillsRes)

    val mode = modeRes?.optString("mode")?.takeIf { it.isNotBlank() } ?: "walk"
    val volume = volumeRes?.optInt("volume", 80)?.coerceIn(0, 100) ?: 80
    val padStatus = parsePadStatus(padRes)
    val hasPersonDetector = parseDetectorAvailable(personDetRes)
    val hasDuckDetector = parseDetectorAvailable(duckDetRes)

    return RobotCapabilitiesSnapshot(
      firmwareVersion = firmwareVersion,
      modelApi = modelApi,
      connected = true,
      hasPersonDetector = hasPersonDetector,
      hasDuckDetector = hasDuckDetector,
      installedSkills = installedSkills,
      builtInSkills = builtInSkills,
      padStatus = padStatus,
      mode = mode,
      volume = volume,
      capabilities = buildCapabilityList(
        connected = true,
        modelApi = modelApi,
        hasPersonDetector = hasPersonDetector,
        hasDuckDetector = hasDuckDetector,
        padStatus = padStatus,
      ),
      discoveredAtMs = nowMs,
      isSimulated = false,
    )
  }

  fun disconnectedSnapshot(nowMs: Long = System.currentTimeMillis()): RobotCapabilitiesSnapshot =
    RobotCapabilitiesSnapshot(
      firmwareVersion = "–",
      modelApi = 0,
      connected = false,
      hasPersonDetector = false,
      hasDuckDetector = false,
      installedSkills = emptyList(),
      builtInSkills = emptyList(),
      padStatus = "disconnected",
      mode = "walk",
      volume = 80,
      capabilities = buildCapabilityList(
        connected = false,
        modelApi = 0,
        hasPersonDetector = false,
        hasDuckDetector = false,
        padStatus = "disconnected",
      ),
      discoveredAtMs = nowMs,
      isSimulated = false,
    )

  fun simulatedSnapshot(
    firmwareVersion: String = "0.26.0-sim",
    modelApi: Int = 3,
    hasPersonDetector: Boolean = true,
    hasDuckDetector: Boolean = true,
    installedSkills: List<String> = listOf("polite-bow"),
    builtInSkills: List<String> = DEFAULT_BUILTIN_SKILLS,
    padStatus: String = "connected",
    mode: String = "walk",
    volume: Int = 80,
    nowMs: Long = System.currentTimeMillis(),
  ): RobotCapabilitiesSnapshot = RobotCapabilitiesSnapshot(
    firmwareVersion = firmwareVersion,
    modelApi = modelApi,
    connected = true,
    hasPersonDetector = hasPersonDetector,
    hasDuckDetector = hasDuckDetector,
    installedSkills = installedSkills,
    builtInSkills = builtInSkills,
    padStatus = padStatus,
    mode = mode,
    volume = volume.coerceIn(0, 100),
    capabilities = buildCapabilityList(
      connected = true,
      modelApi = modelApi,
      hasPersonDetector = hasPersonDetector,
      hasDuckDetector = hasDuckDetector,
      padStatus = padStatus,
    ),
    discoveredAtMs = nowMs,
    isSimulated = true,
  )

  private fun parseSkillsResponse(res: JSONObject?): Pair<List<String>, List<String>> {
    if (res == null) return DEFAULT_BUILTIN_SKILLS to emptyList()
    val builtIn = mutableListOf<String>()
    val installed = mutableListOf<String>()

    fun collectArray(arr: JSONArray?, target: MutableList<String>) {
      if (arr == null) return
      for (i in 0 until arr.length()) {
        val item = arr.opt(i)
        when (item) {
          is String -> if (item.isNotBlank()) target.add(item)
          is JSONObject -> {
            val name = item.optString("name").ifBlank { item.optString("id") }
            if (name.isNotBlank()) {
              if (item.optBoolean("built_in", false)) builtIn.add(name) else target.add(name)
            }
          }
        }
      }
    }

    collectArray(res.optJSONArray("built_in"), builtIn)
    collectArray(res.optJSONArray("builtin"), builtIn)
    collectArray(res.optJSONArray("installed"), installed)
    collectArray(res.optJSONArray("custom"), installed)

    val generic = res.optJSONArray("skills")
    if (generic != null) {
      for (i in 0 until generic.length()) {
        val item = generic.opt(i)
        when (item) {
          is String -> if (item.isNotBlank()) {
            if (item in DEFAULT_BUILTIN_SKILLS) builtIn.add(item) else installed.add(item)
          }
          is JSONObject -> {
            val name = item.optString("name").ifBlank { item.optString("id") }
            if (name.isNotBlank()) {
              if (item.optBoolean("built_in", name in DEFAULT_BUILTIN_SKILLS)) {
                builtIn.add(name)
              } else {
                installed.add(name)
              }
            }
          }
        }
      }
    }

    return builtIn.distinct() to installed.distinct()
  }

  private fun parsePadStatus(res: JSONObject?): String {
    if (res == null) return "unknown"
    val explicit = res.optString("status").trim()
    if (explicit.isNotEmpty()) return explicit
    return if (res.optBoolean("connected", false)) "connected" else "disconnected"
  }

  private fun parseDetectorAvailable(res: JSONObject?): Boolean {
    if (res == null) return false
    return res.optBoolean("available", false) ||
      res.optBoolean("installed", false) ||
      res.optBoolean("ok", false)
  }

  private fun buildCapabilityList(
    connected: Boolean,
    modelApi: Int,
    hasPersonDetector: Boolean,
    hasDuckDetector: Boolean,
    padStatus: String,
  ): List<DeviceCapability> {
    if (!connected) {
      return listOf(
        DeviceCapability("wifi_rpc", "WLAN-Steuerung (Port 9444)", CapabilityStatus.DISCONNECTED, "Bitte zuerst mit einer Microduck verbinden."),
        DeviceCapability("mouth_v1_policies", "Mund-Policies (65→15, API 3)", CapabilityStatus.DISCONNECTED, "Verbindung erforderlich.", requiredModelApi = 3),
        DeviceCapability("person_detector", "Personenerkennung auf der Ente", CapabilityStatus.DISCONNECTED, "Verbindung erforderlich."),
        DeviceCapability("duck_detector", "Entenerkennung auf der Ente", CapabilityStatus.DISCONNECTED, "Verbindung erforderlich."),
        DeviceCapability("gamepad_pad", "Bluetooth-Controller (padd)", CapabilityStatus.DISCONNECTED, "Verbindung erforderlich."),
        DeviceCapability("robotd_toml_ssh", "Erweiterte Geräte-Konfiguration", CapabilityStatus.REQUIRES_SSH, "Wird über robotctl / SSH auf der Microduck geändert."),
      )
    }

    return listOf(
      DeviceCapability(
        id = "wifi_rpc",
        labelDe = "WLAN-Steuerung (Port 9444)",
        status = CapabilityStatus.AVAILABLE,
        detailDe = "Verschlüsselte Noise-RPC-Verbindung aktiv.",
      ),
      DeviceCapability(
        id = "mouth_v1_policies",
        labelDe = "Mund-Policies (65→15, API 3)",
        status = if (modelApi >= 3) CapabilityStatus.AVAILABLE else CapabilityStatus.MISSING_FIRMWARE,
        detailDe = if (modelApi >= 3) {
          "Firmware unterstützt Model-API $modelApi (inkl. mouth-v1)."
        } else {
          "Aktuelle Firmware nutzt Model-API $modelApi. Für Mund-Policies ist API 3 nötig."
        },
        requiredModelApi = 3,
      ),
      DeviceCapability(
        id = "person_detector",
        labelDe = "Personenerkennung auf der Ente",
        status = if (hasPersonDetector) CapabilityStatus.AVAILABLE else CapabilityStatus.MISSING_MODEL,
        detailDe = if (hasPersonDetector) "Personen-Detektor bereit." else "Kein Personen-Detektor auf der Ente installiert.",
      ),
      DeviceCapability(
        id = "duck_detector",
        labelDe = "Entenerkennung auf der Ente",
        status = if (hasDuckDetector) CapabilityStatus.AVAILABLE else CapabilityStatus.MISSING_MODEL,
        detailDe = if (hasDuckDetector) "Enten-Detektor bereit." else "Kein Enten-Detektor auf der Ente installiert.",
      ),
      DeviceCapability(
        id = "gamepad_pad",
        labelDe = "Bluetooth-Controller (padd)",
        status = if (padStatus.equals("connected", ignoreCase = true) || padStatus.equals("ready", ignoreCase = true)) {
          CapabilityStatus.AVAILABLE
        } else {
          CapabilityStatus.DISCONNECTED
        },
        detailDe = "Controller-Status: $padStatus",
      ),
      DeviceCapability(
        id = "robotd_toml_ssh",
        labelDe = "Erweiterte Geräte-Konfiguration",
        status = CapabilityStatus.REQUIRES_SSH,
        detailDe = "Änderungen an robotd.toml erfolgen über robotctl / SSH.",
      ),
    )
  }

  companion object {
    val DEFAULT_BUILTIN_SKILLS: List<String> = listOf(
      "sit_toggle",
      "ground_pick",
      "excited",
      "yes",
      "no",
      "kick_left",
      "kick_right",
    )
  }
}

enum class SettingTransport(val wireName: String) {
  RPC("rpc"),
  APP_LOCAL("app_local"),
  ROBOTD_TOML_SSH("robotd_toml_ssh"),
}

enum class SettingValueType {
  BOOLEAN,
  INT,
  FLOAT,
  ENUM,
  STRING,
}

enum class SettingSaveState {
  IDLE,
  SAVING,
  CONFIRMED,
  FAILED,
  CONFLICT,
}

data class SettingOption(
  val value: String,
  val labelDe: String,
)

data class RobotSettingSection(
  val id: String,
  val titleDe: String,
  val icon: String,
)

data class RobotSettingDef(
  val key: String,
  val sectionId: String,
  val labelDe: String,
  val descriptionDe: String,
  val type: SettingValueType,
  val defaultValue: String,
  val unit: String = "",
  val min: Double? = null,
  val max: Double? = null,
  val step: Double? = null,
  val options: List<SettingOption> = emptyList(),
  val transport: SettingTransport,
  val liveApply: Boolean = false,
  val safetyConfirm: Boolean = false,
  val rpcGet: String? = null,
  val rpcSet: String? = null,
  val requiresRestart: String? = null,
  val requiresDetector: String? = null,
)

data class RobotSettingEntry(
  val def: RobotSettingDef,
  val value: String,
  val defaultValue: String = def.defaultValue,
  val unit: String = def.unit,
  val min: Double? = def.min,
  val max: Double? = def.max,
  val step: Double? = def.step,
  val options: List<SettingOption> = def.options,
  val descriptionDe: String = def.descriptionDe,
  val expertKey: String = def.key,
  val saveState: SettingSaveState = SettingSaveState.IDLE,
  val errorMessageDe: String? = null,
  val externalValue: String? = null,
)

/**
 * Authoritative catalog mirroring `shared/contract/robot_settings_schema.json` (8 structured
 * sections, 26 settings) with clear everyday German explanations and safety confirmation flags.
 */
object RobotSettingsCatalog {
  val sections: List<RobotSettingSection> = listOf(
    RobotSettingSection("attention", "Verhalten & Aufmerksamkeit", "eye"),
    RobotSettingSection("camera", "Kamera & Wahrnehmung", "camera"),
    RobotSettingSection("motion", "Bewegungen & Fahrmodus", "walk"),
    RobotSettingSection("head_beak", "Kopf & Schnabel", "face"),
    RobotSettingSection("audio", "Geräusche & Sprache", "volume"),
    RobotSettingSection("controller", "Controller", "gamepad"),
    RobotSettingSection("autonomous", "Autonomes Verhalten & Spielmodi", "spark"),
    RobotSettingSection("skills", "Skills & Community-Policies", "store"),
  )

  val allDefinitions: List<RobotSettingDef> = listOf(
    // 1. attention
    RobotSettingDef(
      key = "follow.enabled",
      sectionId = "attention",
      labelDe = "Native Verfolgung aktivieren",
      descriptionDe = "Schaltet die eingebaute Personen- und Entenverfolgung direkt auf der Microduck ein.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
      requiresDetector = "person",
    ),
    RobotSettingDef(
      key = "follow.target",
      sectionId = "attention",
      labelDe = "Beobachtungsziel",
      descriptionDe = "Bestimmt, ob deine Ente auf Menschen, andere Enten oder beides achtet.",
      type = SettingValueType.ENUM,
      defaultValue = "person",
      options = listOf(
        SettingOption("person", "Personen"),
        SettingOption("duck", "Andere Enten"),
        SettingOption("any", "Personen & Enten"),
      ),
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.head",
      sectionId = "attention",
      labelDe = "Kopf nachführen",
      descriptionDe = "Dreht und neigt den Kopf sanft in Richtung der beobachteten Person oder Ente.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "true",
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.walk",
      sectionId = "attention",
      labelDe = "Automatisches Hinterherlaufen",
      descriptionDe = "Lässt die Ente dem Ziel aktiv hinterherlaufen. Standardmäßig aus – nur auf freiem Boden aktivieren!",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      safetyConfirm = true,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.person_stop_m",
      sectionId = "attention",
      labelDe = "Abstand zu Personen",
      descriptionDe = "Wie nah die Ente beim Hinterherlaufen an eine Person herangeht, bevor sie anhält.",
      type = SettingValueType.FLOAT,
      defaultValue = "0.30",
      unit = "m",
      min = 0.20,
      max = 1.20,
      step = 0.05,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.max_range_m",
      sectionId = "attention",
      labelDe = "Maximale Erkennungsdistanz",
      descriptionDe = "Weiter entfernte Personen oder Enten werden ignoriert.",
      type = SettingValueType.FLOAT,
      defaultValue = "3.0",
      unit = "m",
      min = 0.8,
      max = 5.0,
      step = 0.2,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.memory_ms",
      sectionId = "attention",
      labelDe = "Aufmerksamkeit nach Sichtverlust",
      descriptionDe = "Bestimmt, wie lange sich deine Ente merkt, wo sie dich zuletzt gesehen hat, bevor sie nach jemand anderem sucht.",
      type = SettingValueType.INT,
      defaultValue = "1500",
      unit = "ms",
      min = 300.0,
      max = 5000.0,
      step = 100.0,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.search_hz",
      sectionId = "attention",
      labelDe = "Suchfrequenz",
      descriptionDe = "Wie oft pro Sekunde nach einer Person gesucht wird, solange niemand im Bild ist.",
      type = SettingValueType.FLOAT,
      defaultValue = "2.0",
      unit = "Hz",
      min = 0.5,
      max = 5.0,
      step = 0.5,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "follow.track_hz",
      sectionId = "attention",
      labelDe = "Verfolgungsfrequenz",
      descriptionDe = "Wie oft pro Sekunde der Blick nachgeführt wird, sobald jemand im Bild ist.",
      type = SettingValueType.FLOAT,
      defaultValue = "8.0",
      unit = "Hz",
      min = 2.0,
      max = 12.0,
      step = 1.0,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "idle.enabled",
      sectionId = "attention",
      labelDe = "Natürliches Umsehen im Leerlauf",
      descriptionDe = "Lässt die Ente nach 2 Sekunden Ruhe neugierig umherschauen, atmen und gelegentlich gähnen.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "true",
      transport = SettingTransport.ROBOTD_TOML_SSH,
      requiresRestart = "robotd",
    ),
    // 2. camera
    RobotSettingDef(
      key = "media.quality",
      sectionId = "camera",
      labelDe = "Videoqualität der Live-Kamera",
      descriptionDe = "Höhere Auflösung liefert schärfere Bilder, verbraucht aber mehr WLAN-Bandbreite und Rechenleistung.",
      type = SettingValueType.ENUM,
      defaultValue = "720p30",
      options = listOf(
        SettingOption("360p30", "360p · 30 fps (sparsam)"),
        SettingOption("720p15", "720p · 15 fps (ausgewogen)"),
        SettingOption("720p30", "720p · 30 fps (Standard)"),
        SettingOption("1080p30", "1080p · 30 fps (sehr scharf)"),
      ),
      transport = SettingTransport.ROBOTD_TOML_SSH,
      requiresRestart = "mediad",
    ),
    RobotSettingDef(
      key = "app.camera_enabled",
      sectionId = "camera",
      labelDe = "Kamera in App aktiv",
      descriptionDe = "Steuert, ob Live-Kamerabilder für Blickkontakt und Bilderkennung verwendet werden dürfen.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "true",
      transport = SettingTransport.APP_LOCAL,
    ),
    RobotSettingDef(
      key = "app.face_gaze_smoothing",
      sectionId = "camera",
      labelDe = "Blick-Glättung (Gesichtserkennung)",
      descriptionDe = "Macht Kopfbewegungen beim Anschauen besonders weich und verhindert unruhiges Zittern.",
      type = SettingValueType.FLOAT,
      defaultValue = "0.35",
      min = 0.10,
      max = 0.85,
      step = 0.05,
      transport = SettingTransport.APP_LOCAL,
    ),
    RobotSettingDef(
      key = "app.face_gaze_deadzone",
      sectionId = "camera",
      labelDe = "Blick-Totzone (gegen Zittern)",
      descriptionDe = "Kleine Bewegungen in der Bildmitte lösen keine unnötigen Mikro-Kopfkorrekturen aus.",
      type = SettingValueType.FLOAT,
      defaultValue = "6.0",
      unit = "%",
      min = 2.0,
      max = 18.0,
      step = 1.0,
      transport = SettingTransport.APP_LOCAL,
    ),
    // 3. motion
    RobotSettingDef(
      key = "robot.mode",
      sectionId = "motion",
      labelDe = "Fortbewegungsart (Füße / Rollen)",
      descriptionDe = "Wechselt zwischen normalem Gehen auf zwei Füßen und dem Roller-Skating-Modus (mit Rollen).",
      type = SettingValueType.ENUM,
      defaultValue = "walk",
      options = listOf(
        SettingOption("walk", "Gehen (walk)"),
        SettingOption("roller", "Rollen (roller)"),
      ),
      transport = SettingTransport.RPC,
      rpcGet = "robot.mode",
      rpcSet = "robot.setMode",
      liveApply = true,
    ),
    RobotSettingDef(
      key = "pad_drive.vx_max",
      sectionId = "motion",
      labelDe = "Maximale Vorwärtsgeschwindigkeit",
      descriptionDe = "Begrenzt, wie schnell die Ente maximal vorwärts läuft.",
      type = SettingValueType.FLOAT,
      defaultValue = "0.28",
      unit = "m/s",
      min = 0.10,
      max = 0.35,
      step = 0.02,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "pad_drive.vyaw_max",
      sectionId = "motion",
      labelDe = "Maximale Drehgeschwindigkeit",
      descriptionDe = "Begrenzt, wie schnell sich die Ente auf der Stelle dreht.",
      type = SettingValueType.FLOAT,
      defaultValue = "0.85",
      unit = "rad/s",
      min = 0.30,
      max = 1.20,
      step = 0.05,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    // 4. head_beak
    RobotSettingDef(
      key = "robot.flashlight",
      sectionId = "head_beak",
      labelDe = "Gesichtslicht (LED)",
      descriptionDe = "Schaltet die integrierte Gesichtsbeleuchtung der Ente direkt ein oder aus.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      transport = SettingTransport.RPC,
      rpcSet = "robot.flashlight",
      liveApply = true,
    ),
    RobotSettingDef(
      key = "app.face_gaze_max_speed",
      sectionId = "head_beak",
      labelDe = "Maximale Kopfgeschwindigkeit (Tracking)",
      descriptionDe = "Begrenzt die Winkelgeschwindigkeit beim automatischen Nachführen des Gesichts.",
      type = SettingValueType.FLOAT,
      defaultValue = "0.65",
      unit = "rad/s",
      min = 0.20,
      max = 1.40,
      step = 0.10,
      transport = SettingTransport.APP_LOCAL,
    ),
    // 5. audio
    RobotSettingDef(
      key = "robot.volume",
      sectionId = "audio",
      labelDe = "Lautstärke der Ente",
      descriptionDe = "Regelt die Hardware-Lautstärke des Lautsprechers deiner Microduck.",
      type = SettingValueType.INT,
      defaultValue = "80",
      unit = "%",
      min = 0.0,
      max = 100.0,
      step = 5.0,
      transport = SettingTransport.RPC,
      rpcGet = "robot.volume",
      rpcSet = "robot.setVolume",
      liveApply = true,
    ),
    RobotSettingDef(
      key = "app.use_duck_speaker",
      sectionId = "audio",
      labelDe = "Tonausgabe über Ente (Port 9446)",
      descriptionDe = "Leitet Sprachantworten direkt an den Lautsprecher der Ente mit synchroner Schnabelbewegung.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "true",
      transport = SettingTransport.APP_LOCAL,
    ),
    RobotSettingDef(
      key = "app.use_duck_mic",
      sectionId = "audio",
      labelDe = "Mikrofon der Ente nutzen (Port 9446)",
      descriptionDe = "Hört direkt über das eingebaute PDM-Mikrofon der Microduck zu.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "true",
      transport = SettingTransport.APP_LOCAL,
    ),
    // 6. controller
    RobotSettingDef(
      key = "pad_imu_head_control.enabled",
      sectionId = "controller",
      labelDe = "Kopfsteuerung durch Controller-Neigen (IMU)",
      descriptionDe = "Neigt und dreht den Kopf der Ente im Modus „Gehen + Kopf“ (Steuerkreuz Rechts) durch Bewegen des Pro Controllers.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    RobotSettingDef(
      key = "pad_imu_head_control.gain",
      sectionId = "controller",
      labelDe = "Empfindlichkeit Controller-IMU",
      descriptionDe = "Verstärkung der Kopfbewegung pro Neigungswinkel des Controllers.",
      type = SettingValueType.FLOAT,
      defaultValue = "1.0",
      unit = "×",
      min = 0.3,
      max = 2.0,
      step = 0.1,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
    // 7. autonomous
    RobotSettingDef(
      key = "robot.autonomous",
      sectionId = "autonomous",
      labelDe = "Autonomes Erkunden (autod)",
      descriptionDe = "Lässt die Ente eigenständig umherwandern, sich umschauen und Hindernissen ausweichen (nur auf freiem Boden!).",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      safetyConfirm = true,
      transport = SettingTransport.RPC,
      rpcSet = "robot.autonomous",
      liveApply = true,
    ),
    RobotSettingDef(
      key = "robot.laserTrack",
      sectionId = "autonomous",
      labelDe = "Laser-Verfolgung",
      descriptionDe = "Die Ente sucht und verfolgt einen roten Laserpunkt auf dem Boden.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      safetyConfirm = true,
      transport = SettingTransport.RPC,
      rpcSet = "robot.laserTrack",
      liveApply = true,
    ),
    RobotSettingDef(
      key = "robot.theremin",
      sectionId = "autonomous",
      labelDe = "ToF-Theremin",
      descriptionDe = "Verwandelt den Abstandssensor im Kopf in ein spielbares Musikinstrument.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      transport = SettingTransport.RPC,
      rpcSet = "robot.theremin",
      liveApply = true,
    ),
    // 8. skills
    RobotSettingDef(
      key = "policy.allow_community",
      sectionId = "skills",
      labelDe = "Community-Skills auf der Ente erlauben",
      descriptionDe = "Erlaubt der Firmware (updaterd), geprüfte Community-Policies außerhalb von pollen-robotics herunterzuladen.",
      type = SettingValueType.BOOLEAN,
      defaultValue = "false",
      safetyConfirm = true,
      transport = SettingTransport.ROBOTD_TOML_SSH,
      liveApply = true,
    ),
  )

  private val byKeyMap: Map<String, RobotSettingDef> = allDefinitions.associateBy { it.key }

  fun byKey(key: String): RobotSettingDef? = byKeyMap[key]

  fun bySection(sectionId: String): List<RobotSettingDef> =
    allDefinitions.filter { it.sectionId == sectionId }

  fun validateValue(def: RobotSettingDef, rawValue: String): Pair<Boolean, String?> {
    val trimmed = rawValue.trim()
    return when (def.type) {
      SettingValueType.BOOLEAN -> {
        if (trimmed == "true" || trimmed == "false") true to null
        else false to "Wert für ${def.labelDe} muss „true“ oder „false“ sein."
      }
      SettingValueType.INT -> {
        val v = trimmed.toIntOrNull()
          ?: return false to "Wert für ${def.labelDe} muss eine ganze Zahl sein."
        if (def.min != null && v < def.min) {
          return false to "${def.labelDe}: $v liegt unter dem Minimum (${def.min.toInt()} ${def.unit})."
        }
        if (def.max != null && v > def.max) {
          return false to "${def.labelDe}: $v liegt über dem Maximum (${def.max.toInt()} ${def.unit})."
        }
        true to null
      }
      SettingValueType.FLOAT -> {
        val v = trimmed.toDoubleOrNull()
          ?: return false to "Wert für ${def.labelDe} muss eine Zahl sein."
        if (!v.isFinite()) return false to "Wert für ${def.labelDe} ist ungültig."
        if (def.min != null && v < def.min - 1e-6) {
          return false to "${def.labelDe}: $v liegt unter dem Minimum (${def.min} ${def.unit})."
        }
        if (def.max != null && v > def.max + 1e-6) {
          return false to "${def.labelDe}: $v liegt über dem Maximum (${def.max} ${def.unit})."
        }
        true to null
      }
      SettingValueType.ENUM -> {
        if (def.options.any { it.value == trimmed }) true to null
        else false to "Unbekannte Option „$trimmed“ für ${def.labelDe}."
      }
      SettingValueType.STRING -> {
        if (trimmed.length <= 256) true to null
        else false to "Wert für ${def.labelDe} ist zu lang."
      }
    }
  }
}

/**
 * Per-duck settings repository with RPC read-back verification, external conflict detection,
 * single-setting reset, and safe `robotctl` SSH command generation.
 */
class RobotSettingsRepository(
  private val store: KeyValueStore,
) {
  constructor(context: Context) : this(SharedPreferencesKeyValueStore(context, PREFS_NAME))

  companion object {
    const val PREFS_NAME = "microduck_robot_settings_v3"
    private val SAFE_KEY_REGEX = Regex("^[a-z0-9_]+(\\.[a-z0-9_]+)+$")
    private val SAFE_TOML_VALUE_REGEX = Regex("^[A-Za-z0-9._-]+$")
  }

  private val stateByDuckAndKey = ConcurrentHashMap<String, Pair<SettingSaveState, String?>>()
  private val externalConflictByDuckAndKey = ConcurrentHashMap<String, String>()

  fun getValue(duckId: String, key: String): String {
    val def = RobotSettingsCatalog.byKey(key) ?: return ""
    return store.getString(DuckScopeKeys.scoped(duckId, "val::$key")) ?: def.defaultValue
  }

  fun getBoolean(duckId: String, key: String): Boolean =
    getValue(duckId, key).equals("true", ignoreCase = true)

  fun getInt(duckId: String, key: String): Int =
    getValue(duckId, key).toIntOrNull()
      ?: RobotSettingsCatalog.byKey(key)?.defaultValue?.toIntOrNull()
      ?: 0

  fun getFloat(duckId: String, key: String): Float =
    getValue(duckId, key).toFloatOrNull()
      ?: RobotSettingsCatalog.byKey(key)?.defaultValue?.toFloatOrNull()
      ?: 0f

  fun getEntry(duckId: String, key: String): RobotSettingEntry? {
    val def = RobotSettingsCatalog.byKey(key) ?: return null
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    val value = store.getString(scoped) ?: def.defaultValue
    val (saveState, err) = stateByDuckAndKey[scoped] ?: (SettingSaveState.IDLE to null)
    val external = externalConflictByDuckAndKey[scoped]
    return RobotSettingEntry(
      def = def,
      value = value,
      saveState = saveState,
      errorMessageDe = err,
      externalValue = external,
    )
  }

  fun getEntries(duckId: String, sectionId: String? = null): List<RobotSettingEntry> {
    val defs = if (sectionId == null) RobotSettingsCatalog.allDefinitions else RobotSettingsCatalog.bySection(sectionId)
    return defs.mapNotNull { getEntry(duckId, it.key) }
  }

  fun setLocalValue(
    duckId: String,
    key: String,
    value: String,
    safetyConfirmed: Boolean = false,
  ): RobotSettingEntry {
    val def = RobotSettingsCatalog.byKey(key)
      ?: throw IllegalArgumentException("Unbekannter Einstellungsschlüssel: $key")
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    val cleanValue = value.trim()

    val (valid, validationErr) = RobotSettingsCatalog.validateValue(def, cleanValue)
    if (!valid) {
      stateByDuckAndKey[scoped] = SettingSaveState.FAILED to validationErr
      return getEntry(duckId, key)!!
    }
    if (def.safetyConfirm && cleanValue == "true" && !safetyConfirmed) {
      val msg = "Sicherheitsbestätigung erforderlich, bevor „${def.labelDe}“ aktiviert wird."
      stateByDuckAndKey[scoped] = SettingSaveState.FAILED to msg
      return getEntry(duckId, key)!!
    }

    store.putString(scoped, cleanValue)
    externalConflictByDuckAndKey.remove(scoped)
    stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to null
    return getEntry(duckId, key)!!
  }

  suspend fun applySetting(
    duckId: String,
    key: String,
    value: String,
    client: PollenWifiLaneClient?,
    safetyConfirmed: Boolean = false,
  ): RobotSettingEntry = applySetting(
    duckId = duckId,
    key = key,
    value = value,
    rpc = client?.let { PollenWifiRpcAdapter(it) },
    safetyConfirmed = safetyConfirmed,
  )

  suspend fun applySetting(
    duckId: String,
    key: String,
    value: String,
    rpc: RobotRpcClient? = null,
    safetyConfirmed: Boolean = false,
  ): RobotSettingEntry {
    val def = RobotSettingsCatalog.byKey(key)
      ?: throw IllegalArgumentException("Unbekannter Einstellungsschlüssel: $key")
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    val cleanValue = value.trim()

    val (valid, validationErr) = RobotSettingsCatalog.validateValue(def, cleanValue)
    if (!valid) {
      stateByDuckAndKey[scoped] = SettingSaveState.FAILED to validationErr
      return getEntry(duckId, key)!!
    }
    if (def.safetyConfirm && cleanValue == "true" && !safetyConfirmed) {
      val msg = "Sicherheitsbestätigung erforderlich, bevor „${def.labelDe}“ aktiviert wird."
      stateByDuckAndKey[scoped] = SettingSaveState.FAILED to msg
      return getEntry(duckId, key)!!
    }

    return when (def.transport) {
      SettingTransport.APP_LOCAL -> {
        store.putString(scoped, cleanValue)
        externalConflictByDuckAndKey.remove(scoped)
        stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to null
        getEntry(duckId, key)!!
      }

      SettingTransport.ROBOTD_TOML_SSH -> {
        store.putString(scoped, cleanValue)
        externalConflictByDuckAndKey.remove(scoped)
        val hint = if (def.requiresRestart != null) {
          "Vorgemerkt. SSH-Befehl ausführen & Dienst „${def.requiresRestart}“ neu starten."
        } else {
          "Vorgemerkt. Über SSH/robotctl auf die Ente anwenden."
        }
        stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to hint
        getEntry(duckId, key)!!
      }

      SettingTransport.RPC -> {
        if (rpc == null || !rpc.isConnected) {
          stateByDuckAndKey[scoped] = SettingSaveState.FAILED to "Keine Verbindung zur Microduck – Einstellung wurde nicht gesendet."
          return getEntry(duckId, key)!!
        }
        stateByDuckAndKey[scoped] = SettingSaveState.SAVING to null
        val rpcSet = def.rpcSet
          ?: run {
            stateByDuckAndKey[scoped] = SettingSaveState.FAILED to "Kein RPC-Schreibbefehl für $key definiert."
            return getEntry(duckId, key)!!
          }
        val params = buildRpcSetParams(key, cleanValue)
        val writeRes = rpc.call(rpcSet, params)
        if (writeRes.isFailure) {
          val err = writeRes.exceptionOrNull()?.message ?: "RPC-Fehler bei $rpcSet"
          stateByDuckAndKey[scoped] = SettingSaveState.FAILED to err
          return getEntry(duckId, key)!!
        }
        val writeObj = writeRes.getOrThrow()
        if (!PollenWifiLaneClient.isAccepted(writeObj)) {
          val reason = PollenWifiLaneClient.rejectionReason(
            writeObj,
            "Einstellung „${def.labelDe}“ vom Roboter abgelehnt (accepted=false).",
          )
          stateByDuckAndKey[scoped] = SettingSaveState.FAILED to reason
          return getEntry(duckId, key)!!
        }

        // Read-back verification when rpcGet is supported
        val rpcGet = def.rpcGet
        if (rpcGet != null) {
          val readBack = rpc.call(rpcGet)
          if (readBack.isFailure) {
            stateByDuckAndKey[scoped] = SettingSaveState.FAILED to "Gesendet, aber Rücklese-Prüfung ($rpcGet) fehlgeschlagen."
            return getEntry(duckId, key)!!
          }
          val actual = extractRpcReadBackValue(key, readBack.getOrThrow())
          if (actual != null && !valuesEquivalent(def, cleanValue, actual)) {
            externalConflictByDuckAndKey[scoped] = actual
            stateByDuckAndKey[scoped] = SettingSaveState.CONFLICT to
              "Abweichung nach Rücklesen: erwartet „$cleanValue“, Ente meldet „$actual“."
            return getEntry(duckId, key)!!
          }
        }

        store.putString(scoped, cleanValue)
        externalConflictByDuckAndKey.remove(scoped)
        stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to null
        getEntry(duckId, key)!!
      }
    }
  }

  /**
   * Detects when the robot's live state (e.g. changed by gamepad or another client) diverges from
   * the value stored for [duckId].
   */
  fun detectExternalConflict(
    duckId: String,
    key: String,
    observedRobotValue: String,
  ): RobotSettingEntry? {
    val def = RobotSettingsCatalog.byKey(key) ?: return null
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    val stored = store.getString(scoped) ?: def.defaultValue
    val cleanObserved = observedRobotValue.trim()
    if (!valuesEquivalent(def, stored, cleanObserved)) {
      externalConflictByDuckAndKey[scoped] = cleanObserved
      stateByDuckAndKey[scoped] = SettingSaveState.CONFLICT to
        "Extern geändert: Ente hat „$cleanObserved“, App-Wert ist „$stored“."
    } else {
      externalConflictByDuckAndKey.remove(scoped)
      if (stateByDuckAndKey[scoped]?.first == SettingSaveState.CONFLICT) {
        stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to null
      }
    }
    return getEntry(duckId, key)
  }

  fun acceptExternalValue(duckId: String, key: String): RobotSettingEntry? {
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    val ext = externalConflictByDuckAndKey.remove(scoped) ?: return getEntry(duckId, key)
    store.putString(scoped, ext)
    stateByDuckAndKey[scoped] = SettingSaveState.CONFIRMED to null
    return getEntry(duckId, key)
  }

  fun resetSetting(duckId: String, key: String): RobotSettingEntry? {
    val def = RobotSettingsCatalog.byKey(key) ?: return null
    val scoped = DuckScopeKeys.scoped(duckId, "val::$key")
    store.remove(scoped)
    externalConflictByDuckAndKey.remove(scoped)
    stateByDuckAndKey[scoped] = SettingSaveState.IDLE to null
    return getEntry(duckId, key)
  }

  fun resetAllForDuck(duckId: String) {
    val prefix = DuckScopeKeys.scoped(duckId, "val::")
    for (k in store.getAllKeys().filter { it.startsWith(prefix) }) {
      store.remove(k)
      stateByDuckAndKey.remove(k)
      externalConflictByDuckAndKey.remove(k)
    }
  }

  /**
   * Builds a safe, injection-free `robotctl` command for `robotd_toml_ssh` settings.
   */
  fun buildRobotctlCommand(key: String, value: String): String {
    require(SAFE_KEY_REGEX.matches(key)) { "Unsicherer Einstellungsschlüssel: $key" }
    val def = RobotSettingsCatalog.byKey(key)
      ?: throw IllegalArgumentException("Unbekannter Einstellungsschlüssel: $key")
    require(def.transport == SettingTransport.ROBOTD_TOML_SSH) {
      "Schlüssel $key wird nicht über robotd.toml/SSH verwaltet (${def.transport.wireName})."
    }
    val clean = value.trim()
    val (valid, err) = RobotSettingsCatalog.validateValue(def, clean)
    require(valid) { err ?: "Ungültiger Wert für $key" }
    require(SAFE_TOML_VALUE_REGEX.matches(clean)) { "Wert enthält unzulässige Zeichen: $clean" }

    val baseCmd = "sudo robotctl configure $key $clean"
    val restart = def.requiresRestart
    return if (restart != null) {
      "$baseCmd && sudo systemctl restart $restart"
    } else {
      baseCmd
    }
  }

  private fun buildRpcSetParams(key: String, value: String): JSONObject = when (key) {
    "robot.volume" -> JSONObject().put("volume", value.toInt())
    "robot.mode" -> JSONObject().put("mode", value)
    "robot.flashlight" -> JSONObject().put("on", value.toBoolean())
    "robot.autonomous" -> JSONObject().put("enabled", value.toBoolean())
    "robot.laserTrack" -> JSONObject().put("enabled", value.toBoolean())
    "robot.theremin" -> JSONObject().put("enabled", value.toBoolean())
    else -> JSONObject().put("value", value)
  }

  private fun extractRpcReadBackValue(key: String, res: JSONObject): String? = when (key) {
    "robot.volume" -> if (res.has("volume")) res.optInt("volume").toString() else null
    "robot.mode" -> res.optString("mode").takeIf { it.isNotBlank() }
    "robot.flashlight" -> when {
      res.has("on") -> res.optBoolean("on").toString()
      res.has("enabled") -> res.optBoolean("enabled").toString()
      else -> null
    }
    "robot.autonomous", "robot.laserTrack", "robot.theremin" ->
      if (res.has("enabled")) res.optBoolean("enabled").toString() else null
    else -> res.optString("value").takeIf { it.isNotBlank() }
  }

  private fun valuesEquivalent(def: RobotSettingDef, a: String, b: String): Boolean = when (def.type) {
    SettingValueType.FLOAT -> {
      val fa = a.toDoubleOrNull()
      val fb = b.toDoubleOrNull()
      fa != null && fb != null && abs(fa - fb) < 1e-4
    }
    SettingValueType.INT -> a.toIntOrNull() == b.toIntOrNull()
    SettingValueType.BOOLEAN -> a.equals(b, ignoreCase = true)
    else -> a.trim() == b.trim()
  }
}
