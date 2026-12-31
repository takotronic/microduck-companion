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
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class SupportedLanguage(
  val code: String,
  val nativeName: String,
  val flag: String,
  val localeTag: String,
  val sttLocale: String,
  val ttsLocale: String,
) {
  DE("de", "Deutsch", "\uD83C\uDDE9\uD83C\uDDEA", "de-DE", "de-DE", "de-DE"),
  EN("en", "English", "\uD83C\uDDEC\uD83C\uDDE7", "en-US", "en-US", "en-US"),
  FR("fr", "Fran\u00E7ais", "\uD83C\uDDEB\uD83C\uDDF7", "fr-FR", "fr-FR", "fr-FR"),
  ES("es", "Espa\u00F1ol", "\uD83C\uDDEA\uD83C\uDDF8", "es-ES", "es-ES", "es-ES"),
  ZH("zh", "\u4E2D\u6587", "\uD83C\uDDE8\uD83C\uDDF3", "zh-CN", "zh-CN", "zh-CN");

  companion object {
    fun fromCode(code: String?): SupportedLanguage? {
      val clean = code?.trim()?.lowercase(Locale.ROOT)?.substringBefore('-')?.substringBefore('_') ?: return null
      return entries.firstOrNull { it.code == clean }
    }
  }
}

data class HelpSection(
  val heading: String,
  val body: String,
  val bullets: List<String> = emptyList(),
)

data class HelpChapter(
  val id: String,
  val title: String,
  val icon: String = "",
  val actionTarget: String = "",
  val summary: String = "",
  val sections: List<HelpSection> = emptyList(),
  val steps: List<String> = emptyList(),
)

data class TroubleshootItem(
  val id: String,
  val symptom: String,
  val icon: String = "",
  val quickAction: String = "",
  val cause: String = "",
  val fix: String = "",
  val steps: List<String> = emptyList(),
  val severity: String = "info",
)

fun detectDefaultLanguage(locale: Locale = Locale.getDefault()): SupportedLanguage =
  I18n.detectDefaultLanguage(locale)

/**
 * Crash-proof 5-language i18n engine (`de`, `en`, `fr`, `es`, `zh`).
 *
 * Resolution fallback chain:
 *   `requested language` -> `en` -> `de` -> built-in minimal defaults -> raw `key`.
 *
 * Supports both Android `assets/i18n/` loading and pure JVM unit testing via
 * [fromJsonMap] / [inMemory].
 */
class I18n private constructor(
  initialLanguage: SupportedLanguage,
  private val stringsByLang: MutableMap<SupportedLanguage, Map<String, String>>,
  private val helpRawJson: String? = null,
) {
  @Volatile
  var language: SupportedLanguage = initialLanguage
    private set

  private val parsedHelpCache = ConcurrentHashMap<SupportedLanguage, Pair<List<HelpChapter>, List<TroubleshootItem>>>()

  fun setLanguage(lang: SupportedLanguage) {
    language = lang
  }

  fun setLanguageCode(code: String): SupportedLanguage {
    val resolved = SupportedLanguage.fromCode(code) ?: SupportedLanguage.EN
    language = resolved
    return resolved
  }

  /**
   * Translates [key] for the active [language] with `{placeholder}` interpolation.
   * Never throws; falls back `requested -> en -> de -> built-in defaults -> key`.
   */
  fun t(key: String, vararg args: Pair<String, String>): String =
    tFor(language, key, *args)

  fun tFor(lang: SupportedLanguage, key: String, vararg args: Pair<String, String>): String {
    val template = resolveTemplate(lang, key) ?: key
    return interpolate(template, args)
  }

  fun hasKey(key: String, lang: SupportedLanguage = language): Boolean =
    stringsByLang[lang]?.containsKey(key) == true

  fun helpChapters(lang: SupportedLanguage = language): List<HelpChapter> =
    loadHelpPair(lang).first

  fun troubleshootItems(lang: SupportedLanguage = language): List<TroubleshootItem> =
    loadHelpPair(lang).second

  private fun resolveTemplate(lang: SupportedLanguage, key: String): String? {
    stringsByLang[lang]?.get(key)?.let { return it }
    if (lang != SupportedLanguage.EN) {
      stringsByLang[SupportedLanguage.EN]?.get(key)?.let { return it }
    }
    if (lang != SupportedLanguage.DE) {
      stringsByLang[SupportedLanguage.DE]?.get(key)?.let { return it }
    }
    BUILTIN_DEFAULTS[lang]?.get(key)?.let { return it }
    BUILTIN_DEFAULTS[SupportedLanguage.EN]?.get(key)?.let { return it }
    BUILTIN_DEFAULTS[SupportedLanguage.DE]?.get(key)?.let { return it }
    return null
  }

  private fun interpolate(template: String, args: Array<out Pair<String, String>>): String {
    if (args.isEmpty() || !template.contains('{')) return template
    var result = template
    for ((k, v) in args) {
      result = result.replace("{$k}", v)
    }
    return result
  }

  private fun loadHelpPair(lang: SupportedLanguage): Pair<List<HelpChapter>, List<TroubleshootItem>> {
    parsedHelpCache[lang]?.let { return it }
    val parsed = parseHelpAndTroubleshooting(helpRawJson, lang)
    parsedHelpCache[lang] = parsed
    return parsed
  }

  companion object {
    const val ASSET_DIR = "i18n"
    const val HELP_ASSET_FILE = "help_and_troubleshooting.json"

    private val BUILTIN_DEFAULTS: Map<SupportedLanguage, Map<String, String>> = mapOf(
      SupportedLanguage.DE to mapOf(
        "app.name" to "Microduck",
        "common.ok" to "OK",
        "common.cancel" to "Abbrechen",
        "common.save" to "Speichern",
        "common.close" to "Schließen",
        "common.stop" to "STOPP",
        "common.connected" to "Verbunden",
        "common.disconnected" to "Getrennt",
        "nav.control" to "Steuern",
        "nav.talk" to "Sprechen",
        "nav.skills" to "Skills",
        "nav.settings" to "Einstellungen",
        "nav.help" to "Hilfe",
      ),
      SupportedLanguage.EN to mapOf(
        "app.name" to "Microduck",
        "common.ok" to "OK",
        "common.cancel" to "Cancel",
        "common.save" to "Save",
        "common.close" to "Close",
        "common.stop" to "STOP",
        "common.connected" to "Connected",
        "common.disconnected" to "Disconnected",
        "nav.control" to "Control",
        "nav.talk" to "Talk",
        "nav.skills" to "Skills",
        "nav.settings" to "Settings",
        "nav.help" to "Help",
      ),
      SupportedLanguage.FR to mapOf(
        "app.name" to "Microduck",
        "common.ok" to "OK",
        "common.cancel" to "Annuler",
        "common.save" to "Enregistrer",
        "common.close" to "Fermer",
        "common.stop" to "STOP",
        "common.connected" to "Connecté",
        "common.disconnected" to "Déconnecté",
        "nav.control" to "Contrôle",
        "nav.talk" to "Parler",
        "nav.skills" to "Compétences",
        "nav.settings" to "Paramètres",
        "nav.help" to "Aide",
      ),
      SupportedLanguage.ES to mapOf(
        "app.name" to "Microduck",
        "common.ok" to "OK",
        "common.cancel" to "Cancelar",
        "common.save" to "Guardar",
        "common.close" to "Cerrar",
        "common.stop" to "PARAR",
        "common.connected" to "Conectado",
        "common.disconnected" to "Desconectado",
        "nav.control" to "Control",
        "nav.talk" to "Hablar",
        "nav.skills" to "Habilidades",
        "nav.settings" to "Ajustes",
        "nav.help" to "Ayuda",
      ),
      SupportedLanguage.ZH to mapOf(
        "app.name" to "Microduck",
        "common.ok" to "确定",
        "common.cancel" to "取消",
        "common.save" to "保存",
        "common.close" to "关闭",
        "common.stop" to "停止",
        "common.connected" to "已连接",
        "common.disconnected" to "已断开",
        "nav.control" to "控制",
        "nav.talk" to "对话",
        "nav.skills" to "技能",
        "nav.settings" to "设置",
        "nav.help" to "帮助",
      ),
    )

    fun detectDefaultLanguage(locale: Locale = Locale.getDefault()): SupportedLanguage =
      SupportedLanguage.fromCode(locale.language) ?: SupportedLanguage.EN

    fun fromAssets(
      context: Context,
      initialLanguage: SupportedLanguage = detectDefaultLanguage(),
    ): I18n {
      val map = LinkedHashMap<SupportedLanguage, Map<String, String>>()
      val assets = context.applicationContext.assets
      for (lang in SupportedLanguage.entries) {
        val raw = runCatching {
          assets.open("$ASSET_DIR/${lang.code}.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        if (!raw.isNullOrBlank()) {
          map[lang] = parseFlatStringMap(raw)
        }
      }
      val helpJson = runCatching {
        assets.open("$ASSET_DIR/$HELP_ASSET_FILE").bufferedReader(Charsets.UTF_8).use { it.readText() }
      }.getOrNull()
      return I18n(initialLanguage, map, helpJson)
    }

    fun fromJsonMap(
      jsonByLangCode: Map<String, String>,
      initialLanguage: SupportedLanguage = SupportedLanguage.EN,
      helpJson: String? = null,
    ): I18n {
      val map = LinkedHashMap<SupportedLanguage, Map<String, String>>()
      for ((code, raw) in jsonByLangCode) {
        val lang = SupportedLanguage.fromCode(code) ?: continue
        map[lang] = parseFlatStringMap(raw)
      }
      return I18n(initialLanguage, map, helpJson)
    }

    fun inMemory(
      entriesByLang: Map<SupportedLanguage, Map<String, String>> = emptyMap(),
      initialLanguage: SupportedLanguage = SupportedLanguage.EN,
      helpJson: String? = null,
    ): I18n = I18n(
      initialLanguage = initialLanguage,
      stringsByLang = entriesByLang.toMutableMap(),
      helpRawJson = helpJson,
    )

    internal fun parseFlatStringMap(rawJson: String): Map<String, String> {
      val out = LinkedHashMap<String, String>()
      try {
        val root = JSONObject(rawJson)
        flattenObject("", root, out)
      } catch (_: Exception) {
        // Crash-proof: ignore malformed JSON
      }
      return out
    }

    private fun flattenObject(prefix: String, obj: JSONObject, out: MutableMap<String, String>) {
      val keys = obj.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        val fullKey = if (prefix.isEmpty()) k else "$prefix.$k"
        val value = obj.opt(k)
        when (value) {
          is JSONObject -> flattenObject(fullKey, value, out)
          is String -> out[fullKey] = value
          is Number, is Boolean -> out[fullKey] = value.toString()
        }
      }
    }

    internal fun parseHelpAndTroubleshooting(
      rawJson: String?,
      lang: SupportedLanguage,
    ): Pair<List<HelpChapter>, List<TroubleshootItem>> {
      if (rawJson.isNullOrBlank()) return emptyList<HelpChapter>() to emptyList()
      return try {
        val root = JSONObject(rawJson)
        // Support both per-language root ({"de": {...}, "en": {...}}) and shared root ({"chapters": [...], "troubleshooting": [...]})
        val langObj = root.optJSONObject(lang.code)
          ?: root.optJSONObject(SupportedLanguage.EN.code)
          ?: root.optJSONObject(SupportedLanguage.DE.code)
          ?: root

        val chaptersArr = langObj.optJSONArray("chapters")
          ?: langObj.optJSONArray("help_chapters")
          ?: root.optJSONArray("chapters")
          ?: root.optJSONArray("help_chapters")
        val chapters = parseChapters(chaptersArr, lang)

        val troubleArr = langObj.optJSONArray("troubleshooting")
          ?: langObj.optJSONArray("troubleshoot")
          ?: langObj.optJSONArray("issues")
          ?: root.optJSONArray("troubleshooting")
          ?: root.optJSONArray("troubleshoot")
        val items = parseTroubleshoot(troubleArr, lang)
        chapters to items
      } catch (_: Exception) {
        emptyList<HelpChapter>() to emptyList()
      }
    }

    private fun pickLocalizedString(obj: JSONObject, field: String, lang: SupportedLanguage): String {
      val v = obj.opt(field)
      return when (v) {
        is String -> v
        is JSONObject -> v.optString(lang.code).ifBlank {
          v.optString(SupportedLanguage.EN.code).ifBlank {
            v.optString(SupportedLanguage.DE.code, "")
          }
        }
        else -> {
          obj.optString("${field}_${lang.code}").ifBlank {
            obj.optString("${field}_en").ifBlank {
              obj.optString("${field}_de", "")
            }
          }
        }
      }
    }

    private fun pickLocalizedStringList(obj: JSONObject, field: String, lang: SupportedLanguage): List<String> {
      val v = obj.opt(field)
      val arr: JSONArray? = when (v) {
        is JSONArray -> v
        is JSONObject -> v.optJSONArray(lang.code)
          ?: v.optJSONArray(SupportedLanguage.EN.code)
          ?: v.optJSONArray(SupportedLanguage.DE.code)
        else -> obj.optJSONArray("${field}_${lang.code}")
          ?: obj.optJSONArray("${field}_en")
          ?: obj.optJSONArray("${field}_de")
      }
      if (arr == null) return emptyList()
      return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val s = arr.optString(i).trim()
          if (s.isNotEmpty()) add(s)
        }
      }
    }

    private fun parseChapters(arr: JSONArray?, lang: SupportedLanguage): List<HelpChapter> {
      if (arr == null) return emptyList()
      return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val id = o.optString("id", "chapter_$i")
          val title = pickLocalizedString(o, "title", lang).ifBlank { id }
          val icon = o.optString("icon", "")
          val actionTarget = o.optString("action_target", "")
          val summary = pickLocalizedString(o, "summary", lang)
            .ifBlank { pickLocalizedString(o, "body", lang) }
          val steps = pickLocalizedStringList(o, "steps", lang)
          val secArr = o.optJSONArray("sections")
          val sections = if (secArr != null) {
            buildList(secArr.length()) {
              for (j in 0 until secArr.length()) {
                val s = secArr.optJSONObject(j) ?: continue
                add(
                  HelpSection(
                    heading = pickLocalizedString(s, "heading", lang)
                      .ifBlank { pickLocalizedString(s, "title", lang) },
                    body = pickLocalizedString(s, "body", lang)
                      .ifBlank { pickLocalizedString(s, "text", lang) },
                    bullets = pickLocalizedStringList(s, "bullets", lang)
                      .ifEmpty { pickLocalizedStringList(s, "steps", lang) },
                  )
                )
              }
            }
          } else {
            emptyList()
          }
          add(
            HelpChapter(
              id = id,
              title = title,
              icon = icon,
              actionTarget = actionTarget,
              summary = summary,
              sections = sections,
              steps = steps,
            )
          )
        }
      }
    }

    private fun parseTroubleshoot(arr: JSONArray?, lang: SupportedLanguage): List<TroubleshootItem> {
      if (arr == null) return emptyList()
      return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
          val o = arr.optJSONObject(i) ?: continue
          val id = o.optString("id", "issue_$i")
          val icon = o.optString("icon", "")
          val quickAction = o.optString("quick_action", "")
          val symptom = pickLocalizedString(o, "symptom", lang)
            .ifBlank { pickLocalizedString(o, "title", lang) }
            .ifBlank { pickLocalizedString(o, "problem", lang) }
          if (symptom.isBlank()) continue
          val cause = pickLocalizedString(o, "causes", lang)
            .ifBlank { pickLocalizedString(o, "cause", lang) }
          val steps = pickLocalizedStringList(o, "fixes", lang)
            .ifEmpty { pickLocalizedStringList(o, "steps", lang) }
          val fix = pickLocalizedString(o, "fix", lang)
            .ifBlank { pickLocalizedString(o, "solution", lang) }
            .ifBlank { steps.joinToString("\n") }
          val severity = o.optString("severity", "info")
          add(
            TroubleshootItem(
              id = id,
              symptom = symptom,
              icon = icon,
              quickAction = quickAction,
              cause = cause,
              fix = fix,
              steps = steps,
              severity = severity,
            )
          )
        }
      }
    }
  }
}
