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

import java.util.Locale

enum class SpeechPlayActivity(val id: String) {
  VOCAB_EXPLORER("vocab_explorer"),
  VERBAL_INSTRUCTIONS("verbal_instructions"),
  STORY_STARTER("story_starter"),
  MEMORY_3D("memory_3d"),
}

data class SpeechPlayActivityInfo(
  val activity: SpeechPlayActivity,
  val title: String,
  val description: String,
)

data class SpeechPlayPromptCard(
  val activity: SpeechPlayActivity,
  val language: SupportedLanguage,
  val roundIndex: Int,
  val title: String,
  val promptText: String,
  val targetWords: List<String>,
  val hintText: String,
  val robotCue: String,
  val disclaimer: String,
)

data class SpeechPlayEvaluation(
  val success: Boolean,
  val matchedKeywords: List<String>,
  val feedbackText: String,
  val robotCue: String,
  val score: Int,
  val roundCompleted: Int,
)

private data class CardTemplate(
  val title: String,
  val promptText: String,
  val targetWords: List<String>,
  val hintText: String,
  val robotCue: String,
)

/**
 * Clean, decoupled experimental speech-and-play module supporting 4 modular activities
 * across all 5 languages (`de`, `en`, `fr`, `es`, `zh`).
 *
 * Safety & ethical boundaries:
 * - Strictly non-therapeutic experimental play (always carries an explicit disclaimer).
 * - Only emits safe, seated robot reaction cues (`nod`, `happy`, `head_tilt`, `chirp`) — NEVER walking!
 */
class SpeechPlayEngine {
  companion object {
    val ALLOWED_ROBOT_CUES: Set<String> = setOf("nod", "happy", "head_tilt", "chirp")

    val DISCLAIMERS: Map<SupportedLanguage, String> = mapOf(
      SupportedLanguage.DE to "Experimentelles Sprach- und Mitmachspiel – kein medizinisches oder sprachtherapeutisches Produkt und kein Ersatz für Logopädie.",
      SupportedLanguage.EN to "Experimental speech and play activity – not a medical or speech-therapy device and not a substitute for professional therapy.",
      SupportedLanguage.FR to "Jeu linguistique expérimental – ce n'est pas un dispositif médical ni orthophonique et ne remplace pas un suivi professionnel.",
      SupportedLanguage.ES to "Juego lingüístico experimental – no es un producto médico ni de logopedia y no sustituye la terapia profesional.",
      SupportedLanguage.ZH to "实验性语言互动游戏——非医疗或语言治疗产品，不能替代专业语言康复训练。",
    )
  }

  private val roundByActivity = mutableMapOf<SpeechPlayActivity, Int>()

  var activeActivity: SpeechPlayActivity = SpeechPlayActivity.VOCAB_EXPLORER
    private set
  var activeLanguage: SupportedLanguage = SupportedLanguage.DE
    private set
  var score: Int = 0
    private set

  private var lastCard: SpeechPlayPromptCard? = null

  fun disclaimerFor(language: SupportedLanguage): String =
    DISCLAIMERS[language] ?: DISCLAIMERS.getValue(SupportedLanguage.EN)

  fun listActivities(language: SupportedLanguage = activeLanguage): List<SpeechPlayActivityInfo> =
    SpeechPlayActivity.entries.map { act ->
      val (title, desc) = activityMetadata(act, language)
      SpeechPlayActivityInfo(act, title, desc)
    }

  fun startActivity(
    activity: SpeechPlayActivity,
    language: SupportedLanguage = activeLanguage,
  ): SpeechPlayPromptCard {
    activeActivity = activity
    activeLanguage = language
    roundByActivity[activity] = 0
    return buildCard(activity, language, 0).also { lastCard = it }
  }

  fun nextCard(
    activity: SpeechPlayActivity = activeActivity,
    language: SupportedLanguage = activeLanguage,
  ): SpeechPlayPromptCard {
    activeActivity = activity
    activeLanguage = language
    val nextRound = (roundByActivity[activity] ?: -1) + 1
    roundByActivity[activity] = nextRound
    return buildCard(activity, language, nextRound).also { lastCard = it }
  }

  fun currentCard(): SpeechPlayPromptCard =
    lastCard ?: startActivity(activeActivity, activeLanguage)

  fun evaluateResponse(
    spokenText: String,
    card: SpeechPlayPromptCard = currentCard(),
  ): SpeechPlayEvaluation {
    val clean = spokenText.trim()
    val norm = normalize(clean)
    val matched = if (clean.isEmpty()) {
      emptyList()
    } else if (card.activity == SpeechPlayActivity.STORY_STARTER) {
      // Story starter rewards any meaningful spoken continuation (>= 2 words or >= 4 CJK chars)
      val words = norm.split(' ').filter { it.isNotBlank() }
      if (words.size >= 2 || (card.language == SupportedLanguage.ZH && clean.length >= 4)) {
        listOf(clean.take(32))
      } else {
        card.targetWords.filter { kw -> matchesKeyword(norm, clean, kw, card.language) }
      }
    } else {
      card.targetWords.filter { kw -> matchesKeyword(norm, clean, kw, card.language) }
    }

    val success = matched.isNotEmpty()
    if (success) {
      score += 1
    }
    val cue = sanitizeCue(if (success) "happy" else "head_tilt")
    val feedback = buildFeedback(card.language, success, card.hintText)

    return SpeechPlayEvaluation(
      success = success,
      matchedKeywords = matched,
      feedbackText = feedback,
      robotCue = cue,
      score = score,
      roundCompleted = card.roundIndex,
    )
  }

  fun reset() {
    roundByActivity.clear()
    score = 0
    lastCard = null
  }

  private fun buildCard(
    activity: SpeechPlayActivity,
    language: SupportedLanguage,
    roundIndex: Int,
  ): SpeechPlayPromptCard {
    val pool = templatesFor(activity, language)
    val tpl = pool[roundIndex % pool.size]
    return SpeechPlayPromptCard(
      activity = activity,
      language = language,
      roundIndex = roundIndex,
      title = tpl.title,
      promptText = tpl.promptText,
      targetWords = tpl.targetWords,
      hintText = tpl.hintText,
      robotCue = sanitizeCue(tpl.robotCue),
      disclaimer = disclaimerFor(language),
    )
  }

  private fun sanitizeCue(raw: String): String =
    if (raw in ALLOWED_ROBOT_CUES) raw else "nod"

  private fun normalize(text: String): String =
    text.lowercase(Locale.ROOT)
      .replace(Regex("""[.,!?;:¡¿„“"'«»()\[\]—–\-，。！？；：、]+"""), " ")
      .replace(Regex("""\s+"""), " ")
      .trim()

  private fun matchesKeyword(norm: String, raw: String, keyword: String, lang: SupportedLanguage): Boolean {
    return if (lang == SupportedLanguage.ZH) {
      raw.contains(keyword)
    } else {
      norm.contains(normalize(keyword))
    }
  }

  private fun buildFeedback(lang: SupportedLanguage, success: Boolean, hint: String): String = when (lang) {
    SupportedLanguage.DE -> if (success) "Super gemacht! Die Ente freut sich." else "Guter Versuch! Tipp: $hint"
    SupportedLanguage.EN -> if (success) "Great job! The duck is cheering for you." else "Nice try! Hint: $hint"
    SupportedLanguage.FR -> if (success) "Bravo ! Le canard est très content." else "Bel essai ! Indice : $hint"
    SupportedLanguage.ES -> if (success) "¡Muy bien! El pato está contento." else "¡Buen intento! Pista: $hint"
    SupportedLanguage.ZH -> if (success) "太棒了！小鸭为你开心。" else "不错的尝试！提示：$hint"
  }

  private fun activityMetadata(activity: SpeechPlayActivity, lang: SupportedLanguage): Pair<String, String> =
    when (activity) {
      SpeechPlayActivity.VOCAB_EXPLORER -> when (lang) {
        SupportedLanguage.DE -> "Wort-Entdecker" to "Benenne bunte Spielsteine und Alltagsdinge laut."
        SupportedLanguage.EN -> "Word Explorer" to "Name colorful play tokens and everyday objects aloud."
        SupportedLanguage.FR -> "Explorateur de mots" to "Nomme à voix haute les jetons colorés et objets du quotidien."
        SupportedLanguage.ES -> "Explorador de palabras" to "Nombra en voz alta las fichas de colores y objetos cotidianos."
        SupportedLanguage.ZH -> "词汇探索" to "大声说出彩色玩具积木和日常物品的名称。"
      }
      SpeechPlayActivity.VERBAL_INSTRUCTIONS -> when (lang) {
        SupportedLanguage.DE -> "Sprach-Kommandos" to "Gib der Ente klare, ruhige Kopf- und Laut-Anweisungen."
        SupportedLanguage.EN -> "Verbal Instructions" to "Give the duck clear, calm head and sound instructions."
        SupportedLanguage.FR -> "Consignes vocales" to "Donne au canard des consignes claires de tête et de son."
        SupportedLanguage.ES -> "Instrucciones verbales" to "Da al pato instrucciones claras y tranquilas de cabeza y sonido."
        SupportedLanguage.ZH -> "语音小指令" to "给小鸭清晰轻柔的头部动作和发声指令。"
      }
      SpeechPlayActivity.STORY_STARTER -> when (lang) {
        SupportedLanguage.DE -> "Geschichten-Starter" to "Erfinde gemeinsam mit der Ente den nächsten Satz."
        SupportedLanguage.EN -> "Story Starter" to "Invent the next sentence of a tiny story together."
        SupportedLanguage.FR -> "Début d'histoire" to "Invente la suite d'une petite histoire avec le canard."
        SupportedLanguage.ES -> "Inicio de historia" to "Inventa la siguiente frase de una pequeña historia."
        SupportedLanguage.ZH -> "故事接龙" to "和小鸭一起续写下一句小故事。"
      }
      SpeechPlayActivity.MEMORY_3D -> when (lang) {
        SupportedLanguage.DE -> "3D-Merkspiel" to "Merke dir die 3D-Spielsteine (Würfel, Becher, Stern, Ring)."
        SupportedLanguage.EN -> "3D Token Memory" to "Remember the 3D-printed play tokens (cube, cup, star, ring)."
        SupportedLanguage.FR -> "Mémoire 3D" to "Mémorise les jetons 3D (cube, gobelet, étoile, anneau)."
        SupportedLanguage.ES -> "Memoria 3D" to "Recuerda las fichas 3D (cubo, vaso, estrella, aro)."
        SupportedLanguage.ZH -> "3D积木记忆" to "记住3D打印玩具的颜色与形状（方块、杯子、星星、圆环）。"
      }
    }

  private fun templatesFor(activity: SpeechPlayActivity, lang: SupportedLanguage): List<CardTemplate> =
    when (activity) {
      SpeechPlayActivity.VOCAB_EXPLORER -> when (lang) {
        SupportedLanguage.DE -> listOf(
          CardTemplate("Roter Würfel", "Halte den roten Würfel hoch und sag deutlich: „Roter Würfel“.", listOf("roter würfel", "würfel", "rot"), "Sag „Roter Würfel“.", "head_tilt"),
          CardTemplate("Blauer Becher", "Zeig den blauen Becher und sag: „Blauer Becher“.", listOf("blauer becher", "becher", "blau"), "Sag „Blauer Becher“.", "nod"),
          CardTemplate("Gelber Stern", "Welcher Spielstein leuchtet gelb? Sag: „Gelber Stern“.", listOf("gelber stern", "stern", "gelb"), "Sag „Gelber Stern“.", "chirp"),
        )
        SupportedLanguage.EN -> listOf(
          CardTemplate("Red Cube", "Hold up the red cube and say clearly: \"Red cube\".", listOf("red cube", "cube", "red"), "Say \"red cube\".", "head_tilt"),
          CardTemplate("Blue Cup", "Show the blue cup and say: \"Blue cup\".", listOf("blue cup", "cup", "blue"), "Say \"blue cup\".", "nod"),
          CardTemplate("Yellow Star", "Which token shines yellow? Say: \"Yellow star\".", listOf("yellow star", "star", "yellow"), "Say \"yellow star\".", "chirp"),
        )
        SupportedLanguage.FR -> listOf(
          CardTemplate("Cube rouge", "Montre le cube rouge et dis clairement : « Cube rouge ».", listOf("cube rouge", "cube", "rouge"), "Dis « cube rouge ».", "head_tilt"),
          CardTemplate("Gobelet bleu", "Montre le gobelet bleu et dis : « Gobelet bleu ».", listOf("gobelet bleu", "gobelet", "bleu"), "Dis « gobelet bleu ».", "nod"),
          CardTemplate("Étoile jaune", "Quel jeton est jaune ? Dis : « Étoile jaune ».", listOf("étoile jaune", "etoile", "jaune"), "Dis « étoile jaune ».", "chirp"),
        )
        SupportedLanguage.ES -> listOf(
          CardTemplate("Cubo rojo", "Sostén el cubo rojo y di claramente: «Cubo rojo».", listOf("cubo rojo", "cubo", "rojo"), "Di «cubo rojo».", "head_tilt"),
          CardTemplate("Vaso azul", "Muestra el vaso azul y di: «Vaso azul».", listOf("vaso azul", "vaso", "azul"), "Di «vaso azul».", "nod"),
          CardTemplate("Estrella amarilla", "¿Qué ficha es amarilla? Di: «Estrella amarilla».", listOf("estrella amarilla", "estrella", "amarilla"), "Di «estrella amarilla».", "chirp"),
        )
        SupportedLanguage.ZH -> listOf(
          CardTemplate("红色方块", "拿起红色方块，清晰说出：“红色方块”。", listOf("红色方块", "方块", "红"), "请说“红色方块”。", "head_tilt"),
          CardTemplate("蓝色杯子", "展示蓝色杯子，并说出：“蓝色杯子”。", listOf("蓝色杯子", "杯子", "蓝"), "请说“蓝色杯子”。", "nod"),
          CardTemplate("黄色星星", "哪一个是黄色的？请说：“黄色星星”。", listOf("黄色星星", "星星", "黄"), "请说“黄色星星”。", "chirp"),
        )
      }

      SpeechPlayActivity.VERBAL_INSTRUCTIONS -> when (lang) {
        SupportedLanguage.DE -> listOf(
          CardTemplate("Freundliches Nicken", "Sag der Ente ruhig: „Nick einmal“.", listOf("nick", "nicken", "ja"), "Sag „Nick einmal“.", "nod"),
          CardTemplate("Enten-Laut", "Bitte die Ente um ein Quaken: „Quak bitte“.", listOf("quak", "zwitscher"), "Sag „Quak“.", "chirp"),
          CardTemplate("Neugieriger Blick", "Sag: „Leg den Kopf schief“ oder „Sei neugierig“.", listOf("kopf", "schief", "neugierig"), "Sag „Sei neugierig“.", "head_tilt"),
        )
        SupportedLanguage.EN -> listOf(
          CardTemplate("Friendly Nod", "Tell the duck calmly: \"Nod please\".", listOf("nod", "yes"), "Say \"nod please\".", "nod"),
          CardTemplate("Duck Chirp", "Ask the duck to chirp: \"Quack please\".", listOf("quack", "chirp"), "Say \"quack please\".", "chirp"),
          CardTemplate("Curious Tilt", "Say: \"Tilt your head\" or \"Be curious\".", listOf("tilt", "curious", "head"), "Say \"be curious\".", "head_tilt"),
        )
        SupportedLanguage.FR -> listOf(
          CardTemplate("Hochement amical", "Dis calmement au canard : « Fais oui de la tête ».", listOf("oui", "tête", "tete"), "Dis « fais oui ».", "nod"),
          CardTemplate("Cri du canard", "Demande au canard de faire coin-coin : « Fais coin-coin ».", listOf("coin", "canard"), "Dis « coin-coin ».", "chirp"),
          CardTemplate("Regard curieux", "Dis : « Penche la tête » ou « Sois curieux ».", listOf("penche", "curieux", "tête"), "Dis « penche la tête ».", "head_tilt"),
        )
        SupportedLanguage.ES -> listOf(
          CardTemplate("Asentir", "Dile al pato con calma: «Di que sí».", listOf("sí", "si", "asiente"), "Di «di que sí».", "nod"),
          CardTemplate("Cua-cua", "Pide al pato que haga cua-cua: «Haz cua-cua».", listOf("cua", "pato"), "Di «cua-cua».", "chirp"),
          CardTemplate("Mirada curiosa", "Di: «Inclina la cabeza» o «Sé curioso».", listOf("inclina", "curioso", "cabeza"), "Di «inclina la cabeza».", "head_tilt"),
        )
        SupportedLanguage.ZH -> listOf(
          CardTemplate("友好点头", "轻声对小鸭说：“点点头”。", listOf("点头", "点点头", "是的"), "请说“点点头”。", "nod"),
          CardTemplate("小鸭叫声", "请小鸭叫一声：“嘎嘎叫”。", listOf("嘎嘎", "叫"), "请说“嘎嘎叫”。", "chirp"),
          CardTemplate("好奇歪头", "对小鸭说：“歪歪头”或“好奇一点”。", listOf("歪头", "歪歪头", "好奇"), "请说“歪歪头”。", "head_tilt"),
        )
      }

      SpeechPlayActivity.STORY_STARTER -> when (lang) {
        SupportedLanguage.DE -> listOf(
          CardTemplate("Am Teich", "Die kleine Ente findet am Teich einen gelben Stern. Wie geht die Geschichte weiter?", listOf("stern", "teich", "ente"), "Erzähl einfach einen kurzen Satz weiter.", "head_tilt"),
          CardTemplate("Der blaue Becher", "Im blauen Becher versteckt sich eine Überraschung. Was könnte darin sein?", listOf("becher", "überraschung"), "Nenn einen Gegenstand oder eine Idee.", "chirp"),
        )
        SupportedLanguage.EN -> listOf(
          CardTemplate("By the Pond", "The little duck discovers a shiny yellow star by the pond. What happens next?", listOf("star", "pond", "duck"), "Add one short sentence to continue.", "head_tilt"),
          CardTemplate("The Blue Cup", "A surprise is hiding under the blue cup. What could it be?", listOf("cup", "surprise"), "Say any fun idea in a short sentence.", "chirp"),
        )
        SupportedLanguage.FR -> listOf(
          CardTemplate("Près de l'étang", "Le petit canard trouve une étoile jaune près de l'étang. Que se passe-t-il ensuite ?", listOf("étoile", "étang", "canard"), "Ajoute une petite phrase pour continuer.", "head_tilt"),
          CardTemplate("Le gobelet bleu", "Une surprise se cache sous le gobelet bleu. Qu'est-ce que cela peut être ?", listOf("gobelet", "surprise"), "Propose une idée en une courte phrase.", "chirp"),
        )
        SupportedLanguage.ES -> listOf(
          CardTemplate("Junto al estanque", "El patito encuentra una estrella amarilla junto al estanque. ¿Qué pasa después?", listOf("estrella", "estanque", "pato"), "Añade una frase corta para continuar.", "head_tilt"),
          CardTemplate("El vaso azul", "Hay una sorpresa escondida bajo el vaso azul. ¿Qué podría ser?", listOf("vaso", "sorpresa"), "Di cualquier idea divertida en una frase.", "chirp"),
        )
        SupportedLanguage.ZH -> listOf(
          CardTemplate("池塘边", "小鸭在池塘边发现了一颗亮晶晶的黄色星星。接下来发生了什么？", listOf("星星", "池塘", "小鸭"), "用一句话接着往下讲吧。", "head_tilt"),
          CardTemplate("蓝色杯子", "蓝色杯子下面藏着一个小惊喜，你觉得里面是什么？", listOf("杯子", "惊喜"), "随便说一个有趣的想法。", "chirp"),
        )
      }

      SpeechPlayActivity.MEMORY_3D -> when (lang) {
        SupportedLanguage.DE -> listOf(
          CardTemplate("Zwei 3D-Steine", "Lege den roten Würfel und den grünen Ring hin. Nenne beide laut!", listOf("würfel", "ring", "rot", "grün"), "Sag „Roter Würfel“ oder „Grüner Ring“.", "chirp"),
          CardTemplate("Was fehlt?", "Verstecke den blauen Becher oder gelben Stern und sag, welches Teil fehlt.", listOf("becher", "stern", "blau", "gelb"), "Nenne den fehlenden Spielstein.", "nod"),
        )
        SupportedLanguage.EN -> listOf(
          CardTemplate("Two 3D Tokens", "Place the red cube and green ring on the table. Name them aloud!", listOf("cube", "ring", "red", "green"), "Say \"red cube\" or \"green ring\".", "chirp"),
          CardTemplate("What's Missing?", "Hide the blue cup or yellow star and say which token is missing.", listOf("cup", "star", "blue", "yellow"), "Name the missing token.", "nod"),
        )
        SupportedLanguage.FR -> listOf(
          CardTemplate("Deux jetons 3D", "Pose le cube rouge et l'anneau vert. Nomme-les à voix haute !", listOf("cube", "anneau", "rouge", "vert"), "Dis « cube rouge » ou « anneau vert ».", "chirp"),
          CardTemplate("Qu'est-ce qui manque ?", "Cache le gobelet bleu ou l'étoile jaune et dis lequel manque.", listOf("gobelet", "étoile", "bleu", "jaune"), "Nomme le jeton manquant.", "nod"),
        )
        SupportedLanguage.ES -> listOf(
          CardTemplate("Dos fichas 3D", "Coloca el cubo rojo y el aro verde. ¡Nómbralos en voz alta!", listOf("cubo", "aro", "rojo", "verde"), "Di «cubo rojo» o «aro verde».", "chirp"),
          CardTemplate("¿Qué falta?", "Esconde el vaso azul o la estrella amarilla y di cuál falta.", listOf("vaso", "estrella", "azul", "amarilla"), "Nombra la ficha que falta.", "nod"),
        )
        SupportedLanguage.ZH -> listOf(
          CardTemplate("两个3D积木", "把红色方块和绿色圆环放在桌上，大声说出它们的名字！", listOf("方块", "圆环", "红", "绿"), "请说“红色方块”或“绿色圆环”。", "chirp"),
          CardTemplate("少了哪一个？", "藏起蓝色杯子或黄色星星，说说少了哪一个积木。", listOf("杯子", "星星", "蓝", "黄"), "说出缺少的积木名称。", "nod"),
        )
      }
    }
}
