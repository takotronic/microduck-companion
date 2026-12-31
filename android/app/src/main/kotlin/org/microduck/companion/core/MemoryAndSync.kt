package org.microduck.companion.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.sqrt

data class LearnedRoutine(
  val id: String,
  val triggerPhrase: String,
  val actions: List<String>,
  val source: String = "user",
  val updatedAtSec: Double = System.currentTimeMillis() / 1000.0,
  val deleted: Boolean = false,
  val controllerButton: String? = null,
  val sequenceStepsJson: String? = null,
)

data class EpisodicMemory(
  val id: String,
  val timestampMs: Long,
  val summary: String,
  val personName: String? = null,
  val objectLabel: String? = null,
  val mood: String = "RUHE",
  val importance: Int = 1,
  val recallCount: Int = 0,
)

data class ObjectVisualProfile(
  val objectId: String,
  val label: String,
  val vector: List<Double>,
  val updatedAtMs: Long = System.currentTimeMillis(),
)

data class LearnedObject(
  val id: String,
  val label: String,
  val category: String,
  val modelVersion: String,
  val views: List<List<Double>>,
  val source: String = "user_confirmed",
  val updatedAtSec: Double = System.currentTimeMillis() / 1000.0,
  val deleted: Boolean = false,
)

data class PersonProfile(
  val id: String,
  val displayName: String,
  val consentGiven: Boolean,
  val vectorsCount: Int,
)

/**
 * Interoperable encrypted .mduck bundle codec (compatible with Windows microduck/memory.py).
 * Never exports robot pairing keys or biometric person profiles.
 */
object EncryptedSyncCodec {
  const val SCHEMA_VERSION = 1

  private fun deriveKeys(passphrase: String, salt: ByteArray): Pair<ByteArray, ByteArray> {
    val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
    val spec = PBEKeySpec(passphrase.toCharArray(), salt, 200_000, 512)
    val dk = factory.generateSecret(spec).encoded
    return dk.copyOfRange(0, 32) to dk.copyOfRange(32, 64)
  }

  private fun xorKeystream(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    var blockIdx = 0
    var pos = 0
    while (pos < data.size) {
      val ctr = byteArrayOf(
        (blockIdx ushr 24).toByte(),
        (blockIdx ushr 16).toByte(),
        (blockIdx ushr 8).toByte(),
        blockIdx.toByte(),
      )
      mac.reset()
      mac.update(nonce)
      mac.update(ctr)
      val block = mac.doFinal()
      val take = minOf(block.size, data.size - pos)
      for (i in 0 until take) {
        out[pos + i] = (data[pos + i].toInt() xor block[i].toInt()).toByte()
      }
      pos += take
      blockIdx += 1
    }
    return out
  }

  fun encrypt(payload: JSONObject, passphrase: String): String {
    require(passphrase.length >= 6) { "Export-Passwort muss mindestens 6 Zeichen haben." }
    val raw = payload.toString().toByteArray(Charsets.UTF_8)
    val rng = SecureRandom()
    val salt = ByteArray(16).also { rng.nextBytes(it) }
    val nonce = ByteArray(12).also { rng.nextBytes(it) }
    val (encKey, _) = deriveKeys(passphrase, salt)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, nonce))
    cipher.updateAAD("microduck-sync-v1".toByteArray(Charsets.UTF_8))
    val ct = cipher.doFinal(raw)

    val b64 = Base64.getEncoder()
    return JSONObject().apply {
      put("format", "microduck-sync")
      put("version", SCHEMA_VERSION)
      put("cipher", "AES-256-GCM")
      put("kdf", "PBKDF2-HMAC-SHA256-200000")
      put("salt", b64.encodeToString(salt))
      put("nonce", b64.encodeToString(nonce))
      put("ciphertext", b64.encodeToString(ct))
    }.toString()
  }

  fun decrypt(envelopeJson: String, passphrase: String): JSONObject {
    val env = JSONObject(envelopeJson)
    require(env.optString("format") == "microduck-sync") { "Unbekanntes Exportformat." }
    require(env.optInt("version", 0) <= SCHEMA_VERSION) { "Exportversion nicht unterstützt." }
    val b64 = Base64.getDecoder()
    val salt = b64.decode(env.getString("salt"))
    val nonce = b64.decode(env.getString("nonce"))
    val ct = b64.decode(env.getString("ciphertext"))
    val (encKey, macKey) = deriveKeys(passphrase, salt)

    val raw = when (val cipherName = env.getString("cipher")) {
      "AES-256-GCM" -> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD("microduck-sync-v1".toByteArray(Charsets.UTF_8))
        cipher.doFinal(ct)
      }
      "HMAC-SHA256-CTR-ETM" -> {
        val expectedMac = Mac.getInstance("HmacSHA256").apply {
          init(SecretKeySpec(macKey, "HmacSHA256"))
          update("microduck-sync-v1".toByteArray(Charsets.UTF_8))
          update(salt)
          update(nonce)
          update(ct)
        }.doFinal()
        val actualMac = b64.decode(env.getString("mac"))
        require(expectedMac.contentEquals(actualMac)) { "Falsches Passwort oder beschädigte Datei." }
        xorKeystream(encKey, nonce, ct)
      }
      else -> throw IllegalArgumentException("Unbekannte Verschlüsselung: $cipherName")
    }
    return JSONObject(String(raw, Charsets.UTF_8))
  }
}

class MicroduckMemoryDb(
  context: Context,
  val embeddingModelVersion: String = "color-patch-v1",
  dbName: String = "microduck_memory.db",
) : SQLiteOpenHelper(context, dbName, null, DB_VERSION) {

  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS routines (
        id TEXT PRIMARY KEY,
        trigger_phrase TEXT NOT NULL,
        actions_json TEXT NOT NULL,
        source TEXT NOT NULL,
        updated_at REAL NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0,
        controller_button TEXT,
        sequence_steps_json TEXT
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS objects (
        id TEXT PRIMARY KEY,
        label TEXT NOT NULL,
        category TEXT NOT NULL,
        model_version TEXT NOT NULL,
        views_json TEXT NOT NULL,
        source TEXT NOT NULL,
        updated_at REAL NOT NULL,
        deleted INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent()
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS person_profiles (
        id TEXT PRIMARY KEY,
        display_name TEXT NOT NULL,
        consent_given INTEGER NOT NULL,
        model_version TEXT NOT NULL,
        vectors_json TEXT NOT NULL,
        created_at REAL NOT NULL
      )
      """.trimIndent()
    )
    ensureV4TablesAndColumns(db)
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
    // Idempotent zero-data-loss migration from v1 -> v2 (and any future re-runs)
    ensureV4TablesAndColumns(db)
  }

  private fun ensureV4TablesAndColumns(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS episodes (
        id TEXT PRIMARY KEY,
        timestamp_ms INTEGER NOT NULL,
        summary TEXT NOT NULL,
        person_name TEXT,
        object_label TEXT,
        mood TEXT NOT NULL DEFAULT 'RUHE',
        importance INTEGER NOT NULL DEFAULT 1,
        recall_count INTEGER NOT NULL DEFAULT 0
      )
      """.trimIndent()
    )
    db.execSQL(
      "CREATE INDEX IF NOT EXISTS idx_episodes_timestamp ON episodes(timestamp_ms DESC)"
    )
    db.execSQL(
      """
      CREATE TABLE IF NOT EXISTS object_visual_profiles (
        object_id TEXT PRIMARY KEY,
        label TEXT NOT NULL,
        vector_json TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      )
      """.trimIndent()
    )
    addColumnIfMissing(db, "routines", "controller_button", "TEXT")
    addColumnIfMissing(db, "routines", "sequence_steps_json", "TEXT")
  }

  private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, sqlType: String) {
    val existingColumns = mutableSetOf<String>()
    db.rawQuery("PRAGMA table_info($table)", null).use { c ->
      val nameIdx = c.getColumnIndex("name")
      while (c.moveToNext()) {
        if (nameIdx >= 0) existingColumns.add(c.getString(nameIdx))
      }
    }
    if (column !in existingColumns) {
      db.execSQL("ALTER TABLE $table ADD COLUMN $column $sqlType")
    }
  }

  fun upsertRoutine(
    id: String,
    phrase: String,
    actions: List<String>,
    source: String = "user",
    controllerButton: String? = null,
    sequenceStepsJson: String? = null,
  ): LearnedRoutine {
    val now = System.currentTimeMillis() / 1000.0
    val cv = ContentValues().apply {
      put("id", id)
      put("trigger_phrase", phrase.trim())
      put("actions_json", JSONArray(actions).toString())
      put("source", source)
      put("updated_at", now)
      put("deleted", 0)
      if (controllerButton != null) put("controller_button", controllerButton.trim()) else putNull("controller_button")
      if (sequenceStepsJson != null) put("sequence_steps_json", sequenceStepsJson) else putNull("sequence_steps_json")
    }
    writableDatabase.insertWithOnConflict("routines", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    return LearnedRoutine(
      id = id,
      triggerPhrase = phrase.trim(),
      actions = actions,
      source = source,
      updatedAtSec = now,
      deleted = false,
      controllerButton = controllerButton?.trim(),
      sequenceStepsJson = sequenceStepsJson,
    )
  }

  fun updateRoutineMetadata(
    id: String,
    controllerButton: String? = null,
    sequenceStepsJson: String? = null,
  ): Boolean {
    val cv = ContentValues().apply {
      if (controllerButton != null) put("controller_button", controllerButton.trim()) else putNull("controller_button")
      if (sequenceStepsJson != null) put("sequence_steps_json", sequenceStepsJson) else putNull("sequence_steps_json")
      put("updated_at", System.currentTimeMillis() / 1000.0)
    }
    return writableDatabase.update("routines", cv, "id=? AND deleted=0", arrayOf(id)) > 0
  }

  fun deleteRoutine(id: String): Boolean {
    val cv = ContentValues().apply {
      put("deleted", 1)
      put("updated_at", System.currentTimeMillis() / 1000.0)
    }
    return writableDatabase.update("routines", cv, "id=? AND deleted=0", arrayOf(id)) > 0
  }

  fun listRoutines(includeDeleted: Boolean = false): List<LearnedRoutine> {
    val where = if (includeDeleted) null else "deleted=0"
    val out = mutableListOf<LearnedRoutine>()
    readableDatabase.query("routines", null, where, null, null, null, "trigger_phrase ASC").use { c ->
      val btnIdx = c.getColumnIndex("controller_button")
      val seqIdx = c.getColumnIndex("sequence_steps_json")
      while (c.moveToNext()) {
        try {
          val arr = JSONArray(c.getString(c.getColumnIndexOrThrow("actions_json")))
          val acts = (0 until arr.length()).map { arr.getString(it) }
          out.add(
            LearnedRoutine(
              id = c.getString(c.getColumnIndexOrThrow("id")),
              triggerPhrase = c.getString(c.getColumnIndexOrThrow("trigger_phrase")),
              actions = acts,
              source = c.getString(c.getColumnIndexOrThrow("source")),
              updatedAtSec = c.getDouble(c.getColumnIndexOrThrow("updated_at")),
              deleted = c.getInt(c.getColumnIndexOrThrow("deleted")) != 0,
              controllerButton = if (btnIdx >= 0 && !c.isNull(btnIdx)) c.getString(btnIdx) else null,
              sequenceStepsJson = if (seqIdx >= 0 && !c.isNull(seqIdx)) c.getString(seqIdx) else null,
            )
          )
        } catch (_: Exception) {
          // Skip corrupt row cleanly instead of crashing
        }
      }
    }
    return out
  }

  // ===============================================================================================
  // Episodic Memory (v4.0)
  // ===============================================================================================

  fun addEpisode(
    summary: String,
    personName: String? = null,
    objectLabel: String? = null,
    mood: String = "RUHE",
    importance: Int = 1,
    id: String = UUID.randomUUID().toString(),
    timestampMs: Long = System.currentTimeMillis(),
  ): EpisodicMemory {
    val cleanSummary = summary.trim()
    require(cleanSummary.isNotEmpty()) { "Episoden-Zusammenfassung darf nicht leer sein." }
    val cleanPerson = personName?.trim()?.takeIf { it.isNotEmpty() }
    val cleanObject = objectLabel?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMood = mood.trim().ifEmpty { "RUHE" }
    val clampedImportance = importance.coerceIn(1, 5)

    val cv = ContentValues().apply {
      put("id", id)
      put("timestamp_ms", timestampMs)
      put("summary", cleanSummary)
      if (cleanPerson != null) put("person_name", cleanPerson) else putNull("person_name")
      if (cleanObject != null) put("object_label", cleanObject) else putNull("object_label")
      put("mood", cleanMood)
      put("importance", clampedImportance)
      put("recall_count", 0)
    }
    writableDatabase.insertWithOnConflict("episodes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    return EpisodicMemory(
      id = id,
      timestampMs = timestampMs,
      summary = cleanSummary,
      personName = cleanPerson,
      objectLabel = cleanObject,
      mood = cleanMood,
      importance = clampedImportance,
      recallCount = 0,
    )
  }

  fun listEpisodes(limit: Int = 50): List<EpisodicMemory> {
    val safeLimit = limit.coerceIn(1, 500)
    val out = mutableListOf<EpisodicMemory>()
    readableDatabase.query(
      "episodes",
      null,
      null,
      null,
      null,
      null,
      "timestamp_ms DESC",
      safeLimit.toString(),
    ).use { c ->
      val pIdx = c.getColumnIndex("person_name")
      val oIdx = c.getColumnIndex("object_label")
      while (c.moveToNext()) {
        try {
          out.add(
            EpisodicMemory(
              id = c.getString(c.getColumnIndexOrThrow("id")),
              timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
              summary = c.getString(c.getColumnIndexOrThrow("summary")),
              personName = if (pIdx >= 0 && !c.isNull(pIdx)) c.getString(pIdx) else null,
              objectLabel = if (oIdx >= 0 && !c.isNull(oIdx)) c.getString(oIdx) else null,
              mood = c.getString(c.getColumnIndexOrThrow("mood")),
              importance = c.getInt(c.getColumnIndexOrThrow("importance")),
              recallCount = c.getInt(c.getColumnIndexOrThrow("recall_count")),
            )
          )
        } catch (_: Exception) {
          // Skip corrupt row cleanly
        }
      }
    }
    return out
  }

  fun deleteEpisode(id: String): Boolean =
    writableDatabase.delete("episodes", "id=?", arrayOf(id)) > 0

  fun recordEpisodeRecall(id: String): Boolean {
    val db = writableDatabase
    db.execSQL("UPDATE episodes SET recall_count = recall_count + 1 WHERE id = ?", arrayOf(id))
    return readableDatabase.query("episodes", arrayOf("id"), "id=?", arrayOf(id), null, null, null).use {
      it.moveToFirst()
    }
  }

  fun buildVerifiedEpisodicContext(limit: Int = 6): String =
    formatVerifiedEpisodicContext(listEpisodes(limit = limit), limit = limit)

  // ===============================================================================================
  // Visual Object Profiles (v4.0 — 96-D HSV + Gradient Vectors)
  // ===============================================================================================

  fun upsertObjectVisualVector(
    objectId: String,
    label: String,
    vector: List<Double>,
    updatedAtMs: Long = System.currentTimeMillis(),
  ): ObjectVisualProfile {
    val cleanId = objectId.trim()
    val cleanLabel = label.trim().ifEmpty { cleanId }
    require(cleanId.isNotEmpty()) { "objectId darf nicht leer sein." }
    require(vector.isNotEmpty()) { "Objekt-Merkmalsvektor darf nicht leer sein." }

    val vecArr = JSONArray().apply { vector.forEach { put(it) } }
    val cv = ContentValues().apply {
      put("object_id", cleanId)
      put("label", cleanLabel)
      put("vector_json", vecArr.toString())
      put("updated_at", updatedAtMs)
    }
    writableDatabase.insertWithOnConflict("object_visual_profiles", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    return ObjectVisualProfile(
      objectId = cleanId,
      label = cleanLabel,
      vector = vector,
      updatedAtMs = updatedAtMs,
    )
  }

  fun listObjectVisualVectors(): List<ObjectVisualProfile> {
    val out = mutableListOf<ObjectVisualProfile>()
    readableDatabase.query("object_visual_profiles", null, null, null, null, null, "label ASC").use { c ->
      while (c.moveToNext()) {
        try {
          val arr = JSONArray(c.getString(c.getColumnIndexOrThrow("vector_json")))
          val vec = List(arr.length()) { i -> arr.getDouble(i) }
          out.add(
            ObjectVisualProfile(
              objectId = c.getString(c.getColumnIndexOrThrow("object_id")),
              label = c.getString(c.getColumnIndexOrThrow("label")),
              vector = vec,
              updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at")),
            )
          )
        } catch (_: Exception) {
          // Skip corrupt row cleanly
        }
      }
    }
    return out
  }

  fun deleteObjectVisualVector(objectId: String): Boolean =
    writableDatabase.delete("object_visual_profiles", "object_id=?", arrayOf(objectId)) > 0

  fun upsertObject(id: String, label: String, category: String, views: List<List<Double>>): LearnedObject {
    val now = System.currentTimeMillis() / 1000.0
    val viewsArr = JSONArray().apply {
      views.forEach { v -> put(JSONArray(v)) }
    }
    val cv = ContentValues().apply {
      put("id", id)
      put("label", label.trim())
      put("category", category.trim())
      put("model_version", embeddingModelVersion)
      put("views_json", viewsArr.toString())
      put("source", "user_confirmed")
      put("updated_at", now)
      put("deleted", 0)
    }
    writableDatabase.insertWithOnConflict("objects", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    return LearnedObject(id, label.trim(), category.trim(), embeddingModelVersion, views, "user_confirmed", now, false)
  }

  fun deleteObject(id: String): Boolean {
    val cv = ContentValues().apply {
      put("deleted", 1)
      put("views_json", "[]")
      put("updated_at", System.currentTimeMillis() / 1000.0)
    }
    return writableDatabase.update("objects", cv, "id=? AND deleted=0", arrayOf(id)) > 0
  }

  fun listObjects(includeDeleted: Boolean = false): List<LearnedObject> {
    val where = if (includeDeleted) null else "deleted=0"
    val out = mutableListOf<LearnedObject>()
    readableDatabase.query("objects", null, where, null, null, null, "label ASC").use { c ->
      while (c.moveToNext()) {
        try {
          val raw = JSONArray(c.getString(c.getColumnIndexOrThrow("views_json")))
          val views = (0 until raw.length()).map { i ->
            val row = raw.getJSONArray(i)
            (0 until row.length()).map { j -> row.getDouble(j) }
          }
          out.add(
            LearnedObject(
              id = c.getString(c.getColumnIndexOrThrow("id")),
              label = c.getString(c.getColumnIndexOrThrow("label")),
              category = c.getString(c.getColumnIndexOrThrow("category")),
              modelVersion = c.getString(c.getColumnIndexOrThrow("model_version")),
              views = views,
              source = c.getString(c.getColumnIndexOrThrow("source")),
              updatedAtSec = c.getDouble(c.getColumnIndexOrThrow("updated_at")),
              deleted = c.getInt(c.getColumnIndexOrThrow("deleted")) != 0,
            )
          )
        } catch (_: Exception) {
          // Skip corrupt row cleanly instead of crashing
        }
      }
    }
    return out
  }

  fun registerPerson(id: String, name: String, consentGiven: Boolean, vectors: List<List<Double>>): PersonProfile {
    require(consentGiven) { "Einwilligung der Person erforderlich." }
    val vecArr = JSONArray().apply { vectors.forEach { put(JSONArray(it)) } }
    val cv = ContentValues().apply {
      put("id", id)
      put("display_name", name.trim())
      put("consent_given", 1)
      put("model_version", embeddingModelVersion)
      put("vectors_json", vecArr.toString())
      put("created_at", System.currentTimeMillis() / 1000.0)
    }
    writableDatabase.insertWithOnConflict("person_profiles", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    return PersonProfile(id, name.trim(), true, vectors.size)
  }

  fun deletePerson(id: String): Boolean =
    writableDatabase.delete("person_profiles", "id=?", arrayOf(id)) > 0

  fun listPersons(): List<PersonProfile> {
    val out = mutableListOf<PersonProfile>()
    readableDatabase.query("person_profiles", null, null, null, null, null, "display_name ASC").use { c ->
      while (c.moveToNext()) {
        try {
          val raw = JSONArray(c.getString(c.getColumnIndexOrThrow("vectors_json")))
          out.add(
            PersonProfile(
              id = c.getString(c.getColumnIndexOrThrow("id")),
              displayName = c.getString(c.getColumnIndexOrThrow("display_name")),
              consentGiven = c.getInt(c.getColumnIndexOrThrow("consent_given")) != 0,
              vectorsCount = raw.length(),
            )
          )
        } catch (_: Exception) {
          // Skip corrupt row cleanly instead of crashing
        }
      }
    }
    return out
  }

  fun loadConsentedPersonVectors(): List<Pair<String, List<List<Double>>>> {
    val out = mutableListOf<Pair<String, List<List<Double>>>>()
    readableDatabase.query("person_profiles", null, "consent_given=1", null, null, null, "display_name ASC").use { c ->
      while (c.moveToNext()) {
        try {
          val name = c.getString(c.getColumnIndexOrThrow("display_name"))
          val raw = JSONArray(c.getString(c.getColumnIndexOrThrow("vectors_json")))
          val vecs = (0 until raw.length()).map { i ->
            val row = raw.getJSONArray(i)
            (0 until row.length()).map { j -> row.getDouble(j) }
          }
          if (vecs.isNotEmpty()) out.add(name to vecs)
        } catch (_: Exception) {
          // Skip corrupt row cleanly instead of crashing
        }
      }
    }
    return out
  }

  fun appendPersonVectors(id: String, name: String, consentGiven: Boolean, newVectors: List<List<Double>>): PersonProfile {
    require(consentGiven) { "Einwilligung der Person erforderlich." }
    val existing = mutableListOf<List<Double>>()
    readableDatabase.query("person_profiles", arrayOf("vectors_json"), "id=?", arrayOf(id), null, null, null).use { c ->
      if (c.moveToFirst()) {
        try {
          val raw = JSONArray(c.getString(0))
          for (i in 0 until raw.length()) {
            val row = raw.getJSONArray(i)
            existing.add((0 until row.length()).map { j -> row.getDouble(j) })
          }
        } catch (_: Exception) {
          // Ignore corrupt previous vector payload and overwrite with fresh vectors
        }
      }
    }
    val combined = (existing + newVectors).takeLast(20)
    return registerPerson(id, name, true, combined)
  }

  fun exportEncrypted(passphrase: String): String {
    val routinesArr = JSONArray().apply {
      listRoutines(includeDeleted = true).forEach { r ->
        put(JSONObject().apply {
          put("id", r.id)
          put("trigger_phrase", r.triggerPhrase)
          put("actions", JSONArray(r.actions))
          put("source", r.source)
          put("updated_at", r.updatedAtSec)
          put("deleted", r.deleted)
        })
      }
    }
    val objectsArr = JSONArray().apply {
      listObjects(includeDeleted = true).forEach { o ->
        put(JSONObject().apply {
          put("id", o.id)
          put("label", o.label)
          put("category", o.category)
          put("model_version", o.modelVersion)
          put("views", JSONArray().apply { o.views.forEach { put(JSONArray(it)) } })
          put("source", o.source)
          put("updated_at", o.updatedAtSec)
          put("deleted", o.deleted)
        })
      }
    }
    val payload = JSONObject().apply {
      put("schema_version", EncryptedSyncCodec.SCHEMA_VERSION)
      put("exported_at", System.currentTimeMillis() / 1000.0)
      put("embedding_model_version", embeddingModelVersion)
      put("routines", routinesArr)
      put("objects", objectsArr)
      put("preferences", JSONObject())
      put("excluded_by_policy", JSONArray(listOf("robot_pairing_keys", "person_profiles")))
    }
    return EncryptedSyncCodec.encrypt(payload, passphrase)
  }

  fun applyEncryptedImport(envelopeJson: String, passphrase: String): String {
    val payload = EncryptedSyncCodec.decrypt(envelopeJson, passphrase)
    val localR = listRoutines(includeDeleted = true).associateBy { it.id }
    val localO = listObjects(includeDeleted = true).associateBy { it.id }
    var rApplied = 0
    var oApplied = 0
    var relearn = 0

    val db = writableDatabase
    db.beginTransaction()
    try {
      val routines = payload.optJSONArray("routines") ?: JSONArray()
      for (i in 0 until routines.length()) {
        val r = routines.optJSONObject(i) ?: continue
        val id = r.optString("id").takeIf { it.isNotBlank() } ?: continue
        val updatedAt = r.optDouble("updated_at", Double.NaN)
        if (!updatedAt.isFinite()) continue
        val loc = localR[id]
        if (loc != null && loc.updatedAtSec >= updatedAt) continue
        val cv = ContentValues().apply {
          put("id", id)
          put("trigger_phrase", r.optString("trigger_phrase", ""))
          put("actions_json", r.optJSONArray("actions")?.toString() ?: "[]")
          put("source", r.optString("source", "sync"))
          put("updated_at", updatedAt)
          put("deleted", if (r.optBoolean("deleted", false)) 1 else 0)
        }
        db.insertWithOnConflict("routines", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        rApplied++
      }

      val objs = payload.optJSONArray("objects") ?: JSONArray()
      for (i in 0 until objs.length()) {
        val o = objs.optJSONObject(i) ?: continue
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
        val updatedAt = o.optDouble("updated_at", Double.NaN)
        if (!updatedAt.isFinite()) continue
        val loc = localO[id]
        if (loc != null && loc.updatedAtSec >= updatedAt) continue
        val deleted = o.optBoolean("deleted", false)
        val compatible = o.optString("model_version") == embeddingModelVersion
        if (!compatible && !deleted) relearn++
        val cv = ContentValues().apply {
          put("id", id)
          put("label", o.optString("label", ""))
          put("category", o.optString("category", "objekt"))
          put("model_version", embeddingModelVersion)
          put("views_json", if (compatible && !deleted) o.optJSONArray("views")?.toString() ?: "[]" else "[]")
          put("source", o.optString("source", "sync"))
          put("updated_at", updatedAt)
          put("deleted", if (deleted) 1 else 0)
        }
        db.insertWithOnConflict("objects", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        oApplied++
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
    return "Importiert: $rApplied Routinen, $oApplied Dinge (Nachlernen nötig: $relearn)."
  }

  companion object {
    const val DB_VERSION = 2

    private val EPISODE_DATE_FORMAT: DateTimeFormatter =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /**
     * Formats ONLY real recorded [episodes] with timestamps and an explicit anti-hallucination rule
     * instructing the LLM never to invent shared memories or past events.
     */
    fun formatVerifiedEpisodicContext(
      episodes: List<EpisodicMemory>,
      limit: Int = 6,
      zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
      val rule = "REGEL (Anti-Halluzination): Nutze AUSSCHLIESSLICH diese real gespeicherten Erinnerungen. Erfinde NIEMALS gemeinsame Erlebnisse, Gespräche oder Erinnerungen!"
      val selected = episodes
        .filter { it.summary.isNotBlank() }
        .sortedByDescending { it.timestampMs }
        .take(limit.coerceIn(1, 50))

      if (selected.isEmpty()) {
        return "VERIFIZIERTE EPISODEN: Keine Einträge gespeichert.\n$rule"
      }

      val sb = StringBuilder()
      sb.append("VERIFIZIERTE EPISODEN (nur echte gespeicherte Einträge):\n")
      for (ep in selected) {
        val dateStr = EPISODE_DATE_FORMAT.format(Instant.ofEpochMilli(ep.timestampMs).atZone(zoneId))
        sb.append("- [").append(dateStr).append("] ").append(ep.summary.trim())
        val tags = buildList {
          ep.personName?.takeIf { it.isNotBlank() }?.let { add("Person=$it") }
          ep.objectLabel?.takeIf { it.isNotBlank() }?.let { add("Objekt=$it") }
          if (ep.mood.isNotBlank()) add("Stimmung=${ep.mood}")
        }
        if (tags.isNotEmpty()) {
          sb.append(" (").append(tags.joinToString(", ")).append(")")
        }
        sb.append('\n')
      }
      sb.append(rule)
      return sb.toString()
    }

    fun cosineSimilarity(a: List<Double>, b: List<Double>): Double {
      if (a.isEmpty() || a.size != b.size) return 0.0
      var dot = 0.0
      var na = 0.0
      var nb = 0.0
      for (i in a.indices) {
        dot += a[i] * b[i]
        na += a[i] * a[i]
        nb += b[i] * b[i]
      }
      if (na == 0.0 || nb == 0.0) return 0.0
      return dot / (sqrt(na) * sqrt(nb))
    }
  }
}
