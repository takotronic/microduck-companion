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

package org.microduck.companion.ui.main

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.microduck.companion.core.HelpChapter
import org.microduck.companion.core.I18n
import org.microduck.companion.core.SupportedLanguage
import org.microduck.companion.core.TroubleshootItem

private data class HelpPalette(
  val bg: Color,
  val surface: Color,
  val heroBg: Color,
  val heroFg: Color,
  val ink: Color,
  val subInk: Color,
  val shadow: Color,
  val primary: Color,
  val primaryFg: Color,
  val accent1: Color,
  val accent2: Color,
  val accent3: Color,
  val accent4: Color,
  val mint: Color,
  val stop: Color,
  val radius: Dp,
)

private fun helpPaletteFor(uiTheme: String): HelpPalette =
  if (uiTheme.equals("sketchbook", ignoreCase = true)) {
    HelpPalette(
      bg = Color(0xFFFAF6EC),
      surface = Color(0xFFFFFFFF),
      heroBg = Color(0xFFFFD23F),
      heroFg = Color(0xFF111116),
      ink = Color(0xFF111116),
      subInk = Color(0xFF2E2B24),
      shadow = Color(0xFF111116),
      primary = Color(0xFF1D4ED8),
      primaryFg = Color(0xFFFFFFFF),
      accent1 = Color(0xFF3BE8A8),
      accent2 = Color(0xFFE84524),
      accent3 = Color(0xFFCDB4FF),
      accent4 = Color(0xFFFFD23F),
      mint = Color(0xFF3BE8A8),
      stop = Color(0xFFD91E36),
      radius = 10.dp,
    )
  } else {
    HelpPalette(
      bg = Color(0xFFF4EFE6),
      surface = Color(0xFFFFFFFF),
      heroBg = Color(0xFF1A142D),
      heroFg = Color(0xFFFFFFFF),
      ink = Color(0xFF111116),
      subInk = Color(0xFF332E45),
      shadow = Color(0xFF111116),
      primary = Color(0xFFFFE14D),
      primaryFg = Color(0xFF111116),
      accent1 = Color(0xFF38E8F8),
      accent2 = Color(0xFFE62E83),
      accent3 = Color(0xFFC4B0FF),
      accent4 = Color(0xFFFFE14D),
      mint = Color(0xFF3BE8A8),
      stop = Color(0xFFD91E36),
      radius = 12.dp,
    )
  }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelpCenterOverlay(
  uiTheme: String,
  i18n: I18n,
  language: SupportedLanguage,
  onStartTutorial: () -> Unit,
  onQuickAction: (actionId: String) -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { helpPaletteFor(uiTheme) }
  var selectedSubTab by remember { mutableIntStateOf(0) } // 0 = Guides, 1 = Troubleshooting
  var searchQuery by remember { mutableStateOf("") }
  var expandedChapterId by remember { mutableStateOf<String?>("setup") }
  var expandedIssueId by remember { mutableStateOf<String?>("not_found") }

  val allChapters = remember(i18n, language) { i18n.helpChapters(language) }
  val allIssues = remember(i18n, language) { i18n.troubleshootItems(language) }

  val q = searchQuery.trim().lowercase()
  val filteredChapters = remember(allChapters, q) {
    if (q.isEmpty()) allChapters
    else allChapters.filter { ch ->
      ch.title.lowercase().contains(q) ||
        ch.summary.lowercase().contains(q) ||
        ch.steps.any { it.lowercase().contains(q) } ||
        ch.sections.any { it.heading.lowercase().contains(q) || it.body.lowercase().contains(q) }
    }
  }
  val filteredIssues = remember(allIssues, q) {
    if (q.isEmpty()) allIssues
    else allIssues.filter { issue ->
      issue.symptom.lowercase().contains(q) ||
        issue.cause.lowercase().contains(q) ||
        issue.fix.lowercase().contains(q) ||
        issue.steps.any { it.lowercase().contains(q) }
    }
  }

  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = modifier
      .fillMaxWidth()
      .testTag("help_center_overlay")
      .padding(end = 4.dp, bottom = 4.dp)
      .drawBehind {
        val off = 4.dp.toPx()
        val r = pal.radius.toPx()
        drawRoundRect(
          color = pal.shadow,
          topLeft = Offset(off, off),
          size = size,
          cornerRadius = CornerRadius(r, r),
        )
      }
      .background(pal.bg, shape)
      .border(2.5.dp, pal.ink, shape)
      .padding(14.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
      // Header card
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.heroBg, shape)
          .border(2.5.dp, pal.ink, shape)
          .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
              text = "❓ ${i18n.tFor(language, "help.center_title")}",
              color = pal.heroFg,
              fontSize = 15.sp,
              fontWeight = FontWeight.Black,
            )
            Text(
              text = i18n.tFor(language, "help.center_subtitle"),
              color = pal.heroFg.copy(alpha = 0.88f),
              fontSize = 11.sp,
              fontWeight = FontWeight.Medium,
            )
          }
          Spacer(Modifier.width(8.dp))
          HelpBtn(
            text = "✕",
            pal = pal,
            bg = pal.surface,
            fg = pal.ink,
            padH = 10.dp,
            padV = 7.dp,
            onClick = onDismiss,
            modifier = Modifier.testTag("help_close_btn"),
          )
        }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Box(
            modifier = Modifier
              .background(pal.mint, RoundedCornerShape(6.dp))
              .border(1.5.dp, pal.ink, RoundedCornerShape(6.dp))
              .padding(horizontal = 8.dp, vertical = 4.dp),
          ) {
            Text(
              text = "✓ ${i18n.tFor(language, "help.offline_badge")}",
              color = pal.ink,
              fontSize = 10.sp,
              fontWeight = FontWeight.Black,
            )
          }
          HelpBtn(
            text = "📖 ${i18n.tFor(language, "help.start_tutorial")}",
            pal = pal,
            bg = pal.primary,
            fg = pal.primaryFg,
            padH = 10.dp,
            padV = 5.dp,
            fontSizeSp = 11,
            onClick = onStartTutorial,
            modifier = Modifier.testTag("help_start_tutorial_btn"),
          )
        }
      }

      // Live search input (tactile Memphis/Sketchbook BasicTextField — crisp border & instant layout)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.surface, shape)
          .border(2.dp, pal.ink, shape)
          .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Text(text = "🔍", fontSize = 14.sp, color = pal.ink)
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          if (searchQuery.isEmpty()) {
            Text(
              text = i18n.tFor(language, "help.search_placeholder"),
              fontSize = 12.sp,
              color = pal.subInk,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          BasicTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            singleLine = true,
            textStyle = TextStyle(color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            cursorBrush = SolidColor(pal.ink),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("help_search_input"),
          )
        }
        if (searchQuery.isNotEmpty()) {
          Text(
            text = "✕",
            fontSize = 13.sp,
            fontWeight = FontWeight.Black,
            color = pal.ink,
            modifier = Modifier
              .clickable { searchQuery = "" }
              .padding(horizontal = 4.dp)
              .testTag("help_search_clear_btn"),
          )
        }
      }

      // 2 Sub-Tabs: Guides vs Troubleshooting
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        HelpBtn(
          text = "📖 ${i18n.tFor(language, "help.tab_guides")} (${filteredChapters.size})",
          pal = pal,
          bg = if (selectedSubTab == 0) pal.accent1 else pal.surface,
          fg = pal.ink,
          fillWidth = true,
          onClick = { selectedSubTab = 0 },
          modifier = Modifier
            .weight(1f)
            .testTag("help_tab_guides"),
        )
        HelpBtn(
          text = "🩺 ${i18n.tFor(language, "help.tab_troubleshoot")} (${filteredIssues.size})",
          pal = pal,
          bg = if (selectedSubTab == 1) pal.accent4 else pal.surface,
          fg = pal.ink,
          fillWidth = true,
          onClick = { selectedSubTab = 1 },
          modifier = Modifier
            .weight(1f)
            .testTag("help_tab_troubleshoot"),
        )
      }

      if (selectedSubTab == 0) {
        if (filteredChapters.isEmpty()) {
          EmptyHelpCard(pal = pal, text = i18n.tFor(language, "help.no_results"))
        } else {
          filteredChapters.forEach { chapter ->
            val expanded = expandedChapterId == chapter.id || q.isNotEmpty()
            HelpChapterCard(
              pal = pal,
              chapter = chapter,
              expanded = expanded,
              actionLabel = helpActionLabel(i18n, language, chapter.actionTarget),
              onToggle = {
                expandedChapterId = if (expandedChapterId == chapter.id) null else chapter.id
              },
              onAction = {
                if (chapter.actionTarget.isNotBlank()) {
                  onQuickAction(chapter.actionTarget)
                }
              },
            )
          }
        }
      } else {
        if (filteredIssues.isEmpty()) {
          EmptyHelpCard(pal = pal, text = i18n.tFor(language, "help.no_results"))
        } else {
          filteredIssues.forEach { issue ->
            val expanded = expandedIssueId == issue.id || q.isNotEmpty()
            TroubleshootCard(
              pal = pal,
              item = issue,
              expanded = expanded,
              causesLabel = i18n.tFor(language, "help.causes_label"),
              fixesLabel = i18n.tFor(language, "help.fixes_label"),
              actionLabel = helpActionLabel(i18n, language, issue.quickAction),
              onToggle = {
                expandedIssueId = if (expandedIssueId == issue.id) null else issue.id
              },
              onQuickAction = {
                if (issue.quickAction.isNotBlank()) {
                  onQuickAction(issue.quickAction)
                }
              },
            )
          }
        }
      }

      HelpBtn(
        text = i18n.tFor(language, "common.close"),
        pal = pal,
        bg = pal.ink,
        fg = Color.White,
        fillWidth = true,
        onClick = onDismiss,
        modifier = Modifier.testTag("help_footer_close_btn"),
      )
  }
}

@Composable
private fun HelpChapterCard(
  pal: HelpPalette,
  chapter: HelpChapter,
  expanded: Boolean,
  actionLabel: String,
  onToggle: () -> Unit,
  onAction: () -> Unit,
) {
  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("help_chapter_${chapter.id}")
      .background(pal.surface, shape)
      .border(2.dp, pal.ink, shape)
      .padding(11.dp),
    verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onToggle),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = "${helpIconGlyph(chapter.icon)} ${chapter.title}",
          color = pal.ink,
          fontSize = 13.sp,
          fontWeight = FontWeight.Black,
        )
        if (chapter.summary.isNotBlank()) {
          Text(
            text = chapter.summary,
            color = pal.subInk,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
          )
        }
      }
      Spacer(Modifier.width(8.dp))
      Text(
        text = if (expanded) "▲" else "▼",
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Black,
      )
    }

    if (expanded) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(1.5.dp)
          .background(pal.ink),
      )
      chapter.steps.forEachIndexed { idx, step ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(7.dp),
          verticalAlignment = Alignment.Top,
        ) {
          Box(
            modifier = Modifier
              .background(pal.accent1, RoundedCornerShape(5.dp))
              .border(1.5.dp, pal.ink, RoundedCornerShape(5.dp))
              .padding(horizontal = 6.dp, vertical = 1.dp),
          ) {
            Text(
              text = "${idx + 1}",
              color = pal.ink,
              fontSize = 10.sp,
              fontWeight = FontWeight.Black,
            )
          }
          Text(
            text = step,
            color = pal.ink,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
          )
        }
      }
      chapter.sections.forEach { sec ->
        if (sec.heading.isNotBlank()) {
          Text(text = sec.heading, color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        if (sec.body.isNotBlank()) {
          Text(text = sec.body, color = pal.subInk, fontSize = 11.sp)
        }
      }
      if (chapter.actionTarget.isNotBlank()) {
        HelpBtn(
          text = "→ $actionLabel",
          pal = pal,
          bg = pal.mint,
          fg = pal.ink,
          fillWidth = true,
          padV = 8.dp,
          fontSizeSp = 11,
          onClick = onAction,
          modifier = Modifier.testTag("help_chapter_action_${chapter.id}"),
        )
      }
    }
  }
}

@Composable
private fun TroubleshootCard(
  pal: HelpPalette,
  item: TroubleshootItem,
  expanded: Boolean,
  causesLabel: String,
  fixesLabel: String,
  actionLabel: String,
  onToggle: () -> Unit,
  onQuickAction: () -> Unit,
) {
  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("help_troubleshoot_${item.id}")
      .background(pal.surface, shape)
      .border(2.dp, pal.ink, shape)
      .padding(11.dp),
    verticalArrangement = Arrangement.spacedBy(7.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .clickable(onClick = onToggle),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "${helpIconGlyph(item.icon)} ${item.symptom}",
        color = pal.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier.weight(1f),
      )
      Spacer(Modifier.width(8.dp))
      Text(
        text = if (expanded) "▲" else "▼",
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Black,
      )
    }

    if (expanded) {
      if (item.cause.isNotBlank()) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(pal.accent4.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
            .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
            .padding(8.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          Text(
            text = causesLabel.uppercase(),
            color = pal.ink,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
          )
          Text(
            text = item.cause,
            color = pal.ink,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
          )
        }
      }

      Text(
        text = fixesLabel.uppercase(),
        color = pal.subInk,
        fontSize = 10.sp,
        fontWeight = FontWeight.Black,
      )

      val fixSteps = item.steps.ifEmpty {
        item.fix.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
      }
      fixSteps.forEachIndexed { idx, step ->
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(7.dp),
          verticalAlignment = Alignment.Top,
        ) {
          Box(
            modifier = Modifier
              .background(pal.mint, RoundedCornerShape(5.dp))
              .border(1.5.dp, pal.ink, RoundedCornerShape(5.dp))
              .padding(horizontal = 6.dp, vertical = 1.dp),
          ) {
            Text(
              text = "${idx + 1}",
              color = pal.ink,
              fontSize = 10.sp,
              fontWeight = FontWeight.Black,
            )
          }
          Text(
            text = step,
            color = pal.ink,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.weight(1f),
          )
        }
      }

      if (item.quickAction.isNotBlank()) {
        HelpBtn(
          text = "⚡ $actionLabel",
          pal = pal,
          bg = pal.primary,
          fg = pal.primaryFg,
          fillWidth = true,
          padV = 8.dp,
          fontSizeSp = 11,
          onClick = onQuickAction,
          modifier = Modifier.testTag("help_quick_action_${item.id}"),
        )
      }
    }
  }
}

@Composable
private fun EmptyHelpCard(pal: HelpPalette, text: String) {
  val shape = RoundedCornerShape(pal.radius)
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .background(pal.surface, shape)
      .border(2.dp, pal.ink, shape)
      .padding(14.dp),
  ) {
    Text(text = text, color = pal.subInk, fontSize = 12.sp, fontWeight = FontWeight.Bold)
  }
}

@Composable
private fun HelpBtn(
  text: String,
  pal: HelpPalette,
  bg: Color,
  fg: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  fillWidth: Boolean = false,
  padH: Dp = 10.dp,
  padV: Dp = 9.dp,
  fontSizeSp: Int = 11,
) {
  val shape = RoundedCornerShape(pal.radius)
  Box(
    modifier = (if (fillWidth) modifier.fillMaxWidth() else modifier)
      .padding(end = 2.dp, bottom = 2.dp)
      .drawBehind {
        val off = 2.dp.toPx()
        val r = pal.radius.toPx()
        drawRoundRect(
          color = pal.shadow,
          topLeft = Offset(off, off),
          size = size,
          cornerRadius = CornerRadius(r, r),
        )
      }
      .clip(shape)
      .background(bg, shape)
      .border(2.dp, pal.ink, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = padH, vertical = padV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text.uppercase(),
      color = fg,
      fontSize = fontSizeSp.sp,
      fontWeight = FontWeight.ExtraBold,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun helpIconGlyph(icon: String): String = when (icon.lowercase()) {
  "wifi" -> "📡"
  "wifi_off" -> "📡"
  "shield" -> "🛡"
  "mic" -> "🎙"
  "brain" -> "🧠"
  "eye" -> "👁"
  "sparkles" -> "✨"
  "gamepad" -> "🎮"
  "sync" -> "📦"
  "qr_code" -> "📷"
  "volume_off" -> "🔇"
  "lock" -> "🔒"
  "chat_error" -> "💬"
  "videocam_off" -> "🎥"
  else -> "📖"
}

private fun helpActionLabel(i18n: I18n, lang: SupportedLanguage, actionId: String): String = when (actionId) {
  "pairing", "scan_lan" -> i18n.tFor(lang, "settings.acc_pairing")
  "safety", "enable_walk" -> i18n.tFor(lang, "settings.acc_safety")
  "audio", "open_audio_wizard" -> i18n.tFor(lang, "settings.acc_audio")
  "ai", "open_ai" -> i18n.tFor(lang, "settings.acc_ai")
  "attention" -> i18n.tFor(lang, "control.sub_attention")
  "skills" -> i18n.tFor(lang, "nav.tab_skills")
  "controller", "open_controller" -> i18n.tFor(lang, "controller.title")
  "backup" -> i18n.tFor(lang, "settings.acc_backup")
  "open_qr" -> "QR Scanner"
  "reconnect_camera" -> i18n.tFor(lang, "control.camera_title")
  else -> i18n.tFor(lang, "common.open_settings")
}
