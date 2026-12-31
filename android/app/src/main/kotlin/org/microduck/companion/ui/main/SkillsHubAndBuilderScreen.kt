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

import android.content.Intent as AndroidIntent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.microduck.companion.core.CustomTrickSequence
import org.microduck.companion.core.HardwareVerification
import org.microduck.companion.core.InstallProgress
import org.microduck.companion.core.InstalledSkillRecord
import org.microduck.companion.core.Posture
import org.microduck.companion.core.RobotCapabilitiesSnapshot
import org.microduck.companion.core.SequenceStep
import org.microduck.companion.core.SkillCatalogItem
import org.microduck.companion.core.SkillCompatStatus
import org.microduck.companion.core.SkillOrigin
import org.microduck.companion.core.SkillSecurityValidator
import org.microduck.companion.core.SkillSortOrder
import org.microduck.companion.core.VisualSequenceEditorStore
import java.util.Locale
import java.util.UUID

private data class SkillsPalette(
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

private fun skillsPaletteFor(uiTheme: String): SkillsPalette =
  if (uiTheme.equals("sketchbook", ignoreCase = true)) {
    SkillsPalette(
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
    SkillsPalette(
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

@Composable
private fun SkillsCard(
  pal: SkillsPalette,
  bgColor: Color = pal.surface,
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(end = 3.dp, bottom = 3.dp)
      .drawBehind {
        val off = 3.dp.toPx()
        val r = pal.radius.toPx()
        drawRoundRect(
          color = pal.shadow,
          topLeft = Offset(off, off),
          size = size,
          cornerRadius = CornerRadius(r, r),
        )
      }
      .background(bgColor, shape)
      .border(2.5.dp, pal.ink, shape)
      .padding(12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    content = content,
  )
}

@Composable
private fun SkillsButton(
  pal: SkillsPalette,
  text: String,
  bg: Color,
  fg: Color,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  tag: String? = null,
) {
  val shape = RoundedCornerShape(pal.radius)
  val actualBg = if (enabled) bg else Color(0xFFE5E2DC)
  val actualFg = if (enabled) fg else Color(0xFF6B6760)
  Box(
    modifier = modifier
      .then(if (tag != null) Modifier.testTag(tag) else Modifier)
      .padding(end = 2.dp, bottom = 2.dp)
      .drawBehind {
        if (enabled) {
          val off = 2.dp.toPx()
          val r = pal.radius.toPx()
          drawRoundRect(
            color = pal.shadow,
            topLeft = Offset(off, off),
            size = size,
            cornerRadius = CornerRadius(r, r),
          )
        }
      }
      .clip(shape)
      .background(actualBg, shape)
      .border(2.dp, pal.ink, shape)
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = 10.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = actualFg,
      fontSize = 11.sp,
      fontWeight = FontWeight.ExtraBold,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun SkillsChip(
  pal: SkillsPalette,
  text: String,
  selected: Boolean,
  selectedBg: Color = pal.primary,
  selectedFg: Color = pal.primaryFg,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  tag: String? = null,
) {
  val shape = RoundedCornerShape(8.dp)
  Box(
    modifier = modifier
      .then(if (tag != null) Modifier.testTag(tag) else Modifier)
      .clip(shape)
      .background(if (selected) selectedBg else pal.surface, shape)
      .border(if (selected) 2.5.dp else 1.5.dp, pal.ink, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 9.dp, vertical = 6.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = if (selected) selectedFg else pal.ink,
      fontSize = 11.sp,
      fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun SkillsBadge(
  pal: SkillsPalette,
  text: String,
  bg: Color,
  fg: Color = pal.ink,
) {
  val shape = RoundedCornerShape(6.dp)
  Box(
    modifier = Modifier
      .background(bg, shape)
      .border(1.5.dp, pal.ink, shape)
      .padding(horizontal = 7.dp, vertical = 3.dp),
  ) {
    Text(
      text = text,
      color = fg,
      fontSize = 10.sp,
      fontWeight = FontWeight.ExtraBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private enum class DiscoverFilter(val labelDe: String) {
  ALL("Alle"),
  OFFICIAL("Offiziell"),
  COMMUNITY("Community"),
  COMPATIBLE("Kompatibel"),
  FAVORITES("Favoriten"),
}

private data class PaletteStepPreset(
  val action: String,
  val labelDe: String,
  val defaultMs: Int,
)

private val SEQUENCE_STEP_PRESETS: List<PaletteStepPreset> = listOf(
  PaletteStepPreset("head_tilt", "Kopf schräg", 800),
  PaletteStepPreset("pause", "Pause", 600),
  PaletteStepPreset("nod", "Nicken", 700),
  PaletteStepPreset("shake_no", "Kopfschütteln", 700),
  PaletteStepPreset("look_left", "Links schauen", 700),
  PaletteStepPreset("look_right", "Rechts schauen", 700),
  PaletteStepPreset("quack", "Quaken", 500),
  PaletteStepPreset("happy", "Freuen", 900),
  PaletteStepPreset("look_center", "Neutral", 600),
  PaletteStepPreset("look_up", "Hoch schauen", 600),
  PaletteStepPreset("look_down", "Runter schauen", 600),
  PaletteStepPreset("beak_open", "Schnabel auf", 500),
  PaletteStepPreset("beak_close", "Schnabel zu", 400),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkillsHubAndBuilderPanel(
  uiTheme: String,
  capabilities: RobotCapabilitiesSnapshot,
  catalogItems: List<SkillCatalogItem>,
  catalogLoading: Boolean,
  catalogError: String?,
  installedSkills: List<InstalledSkillRecord>,
  favorites: Set<String>,
  communityOptIn: Boolean,
  installProgress: InstallProgress?,
  customSequences: List<CustomTrickSequence>,
  activeSequenceId: String?,
  liveDuckConnected: Boolean,
  currentPosture: Posture,
  onRefreshCatalog: (query: String) -> Unit,
  onToggleCommunityOptIn: (Boolean) -> Unit,
  onInstallSkill: (item: SkillCatalogItem, holdDurationS: Double?, command: List<Double>?) -> Unit,
  onUninstallSkill: (skillName: String) -> Unit,
  onExecuteSkill: (skill: InstalledSkillRecord, command: List<Double>?) -> Unit,
  onToggleFavorite: (skillId: String) -> Unit,
  onOpenControllerConfigForSkill: (skillName: String) -> Unit,
  onImportLocalOnnx: () -> Unit,
  onImportFromHfRepo: (repoId: String) -> Unit,
  onSaveSequence: (CustomTrickSequence) -> Unit,
  onSaveUnifiedTrick: ((sequence: CustomTrickSequence, voiceTrigger: String, padButton: String?) -> Unit)? = null,
  onDeleteSequence: (sequenceId: String) -> Unit,
  onRunSequence: (CustomTrickSequence) -> Unit,
  onStopSequence: () -> Unit,
  onOpenDetailItem: ((SkillCatalogItem) -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { skillsPaletteFor(uiTheme) }
  var selectedSubTab by remember { mutableIntStateOf(0) } // 0=control, 1=discover, 2=installed, 3=custom
  var searchQuery by remember { mutableStateOf("") }
  var discoverFilter by remember { mutableStateOf(DiscoverFilter.ALL) }
  var sortOrder by remember { mutableStateOf(SkillSortOrder.POPULARITY) }
  var detailItem by remember { mutableStateOf<SkillCatalogItem?>(null) }

  // Combine built-in firmware skills with installed custom/hub skills for control view
  val mergedControlSkills = remember(capabilities.builtInSkills, installedSkills, favorites) {
    val existingIds = installedSkills.map { it.skillId }.toSet()
    val builtInRecords = capabilities.builtInSkills
      .filter { it.isNotBlank() && it !in existingIds }
      .mapIndexed { idx, name ->
        InstalledSkillRecord(
          skillId = name,
          repoId = null,
          name = name,
          origin = SkillOrigin.BUILT_IN,
          entryPose = if (name.contains("seat", ignoreCase = true) || name.contains("scoot", ignoreCase = true)) "seated" else "standing",
          kind = "episodic",
          modelApi = capabilities.modelApi.coerceAtLeast(1),
          installedAtMs = 0L,
          onnxSha256 = null,
          orderIndex = idx,
          favorite = name in favorites,
        )
      }
    (builtInRecords + installedSkills.map { it.copy(favorite = it.skillId in favorites || (it.repoId != null && it.repoId in favorites)) })
  }

  Box(modifier = modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Header + 4 Sub-Tabs
      SkillsCard(pal = pal, bgColor = pal.heroBg) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "SKILLS-HUB & ABLAUFEDITOR",
              color = pal.heroFg,
              fontSize = 14.sp,
              fontWeight = FontWeight.Black,
            )
            Text(
              text = "Steuern, geprüfte Community-Skills entdecken, ONNX importieren & eigene Abläufe bauen",
              color = pal.heroFg.copy(alpha = 0.85f),
              fontSize = 11.sp,
            )
          }
          Spacer(Modifier.width(8.dp))
          SkillsBadge(
            pal = pal,
            text = "API ${capabilities.modelApi}",
            bg = pal.accent3,
          )
        }

        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          SkillsChip(
            pal = pal,
            text = "▶ Steuerung",
            selected = selectedSubTab == 0,
            selectedBg = pal.mint,
            selectedFg = pal.ink,
            onClick = { selectedSubTab = 0 },
            tag = "skills_tab_control",
          )
          SkillsChip(
            pal = pal,
            text = "🛒 Entdecken",
            selected = selectedSubTab == 1,
            selectedBg = pal.accent1,
            selectedFg = pal.ink,
            onClick = { selectedSubTab = 1 },
            tag = "skills_tab_discover",
          )
          SkillsChip(
            pal = pal,
            text = "📦 Installiert (${installedSkills.size})",
            selected = selectedSubTab == 2,
            selectedBg = pal.accent4,
            selectedFg = pal.ink,
            onClick = { selectedSubTab = 2 },
            tag = "skills_tab_installed",
          )
          SkillsChip(
            pal = pal,
            text = "✨ Eigene & Ablauf",
            selected = selectedSubTab == 3,
            selectedBg = pal.accent3,
            selectedFg = pal.ink,
            onClick = { selectedSubTab = 3 },
            tag = "skills_tab_custom",
          )
        }
      }

      // Live installation progress banner if active outside detail overlay
      if (installProgress != null && detailItem == null) {
        InstallProgressBanner(pal = pal, progress = installProgress)
      }

      when (selectedSubTab) {
        0 -> SkillsControlTab(
          pal = pal,
          skills = mergedControlSkills,
          catalogItems = catalogItems,
          favorites = favorites,
          liveDuckConnected = liveDuckConnected,
          currentPosture = currentPosture,
          onExecuteSkill = onExecuteSkill,
          onToggleFavorite = onToggleFavorite,
          onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
        )

        1 -> SkillsDiscoverTab(
          pal = pal,
          catalogItems = catalogItems,
          catalogLoading = catalogLoading,
          catalogError = catalogError,
          favorites = favorites,
          communityOptIn = communityOptIn,
          searchQuery = searchQuery,
          filter = discoverFilter,
          sortOrder = sortOrder,
          onSearchQueryChange = { searchQuery = it },
          onRefreshCatalog = { onRefreshCatalog(searchQuery) },
          onSelectFilter = { discoverFilter = it },
          onSelectSort = { sortOrder = it },
          onToggleCommunityOptIn = onToggleCommunityOptIn,
          onToggleFavorite = onToggleFavorite,
          onOpenDetail = { item ->
            if (onOpenDetailItem != null) {
              onOpenDetailItem(item)
            } else {
              detailItem = item
            }
          },
        )

        2 -> SkillsInstalledTab(
          pal = pal,
          installedSkills = installedSkills,
          builtInSkills = capabilities.builtInSkills,
          favorites = favorites,
          liveDuckConnected = liveDuckConnected,
          currentPosture = currentPosture,
          onExecuteSkill = onExecuteSkill,
          onUninstallSkill = onUninstallSkill,
          onToggleFavorite = onToggleFavorite,
          onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
        )

        3 -> SkillsCustomAndBuilderTab(
          pal = pal,
          customSequences = customSequences,
          activeSequenceId = activeSequenceId,
          liveDuckConnected = liveDuckConnected,
          onImportLocalOnnx = onImportLocalOnnx,
          onImportFromHfRepo = onImportFromHfRepo,
          onSaveSequence = onSaveSequence,
          onSaveUnifiedTrick = onSaveUnifiedTrick,
          onDeleteSequence = onDeleteSequence,
          onRunSequence = onRunSequence,
          onStopSequence = onStopSequence,
        )
      }
    }

    // Local fallback Skill-Detail-Overlay when not hoisted to root Box in MainScreen
    if (onOpenDetailItem == null) {
      detailItem?.let { selected ->
        val liveItem = catalogItems.firstOrNull { it.repoId == selected.repoId } ?: selected
        val installedRecord = installedSkills.firstOrNull {
          it.repoId == liveItem.repoId || it.name.equals(liveItem.name, ignoreCase = true)
        }
        SkillDetailOverlayModal(
          uiTheme = uiTheme,
          item = liveItem,
          installedRecord = installedRecord,
          communityOptIn = communityOptIn,
          installProgress = installProgress,
          liveDuckConnected = liveDuckConnected,
          currentPosture = currentPosture,
          onDismiss = { detailItem = null },
          onToggleCommunityOptIn = onToggleCommunityOptIn,
          onInstallSkill = onInstallSkill,
          onUninstallSkill = onUninstallSkill,
          onExecuteSkill = onExecuteSkill,
          onOpenControllerConfigForSkill = { skillName ->
            detailItem = null
            onOpenControllerConfigForSkill(skillName)
          },
        )
      }
    }
  }
}

@Composable
private fun InstallProgressBanner(pal: SkillsPalette, progress: InstallProgress) {
  val frac = (progress.step.toFloat() / progress.totalSteps.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
  SkillsCard(pal = pal, bgColor = pal.accent4.copy(alpha = 0.25f)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "INSTALLATION LÄUFT",
        color = pal.ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.Black,
      )
      Text(
        text = "Schritt ${progress.step}/${progress.totalSteps}",
        color = pal.ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFamily = FontFamily.Monospace,
      )
    }
    LinearProgressIndicator(
      progress = { frac },
      color = pal.ink,
      trackColor = pal.surface,
      modifier = Modifier
        .fillMaxWidth()
        .height(8.dp)
        .clip(RoundedCornerShape(4.dp)),
    )
    Text(text = progress.labelDe, color = pal.ink, fontSize = 11.sp)
  }
}

// =================================================================================================
// Sub-Tab 1: Dynamische Skill-Steuerung
// =================================================================================================

@Composable
private fun SkillsControlTab(
  pal: SkillsPalette,
  skills: List<InstalledSkillRecord>,
  catalogItems: List<SkillCatalogItem>,
  favorites: Set<String>,
  liveDuckConnected: Boolean,
  currentPosture: Posture,
  onExecuteSkill: (skill: InstalledSkillRecord, command: List<Double>?) -> Unit,
  onToggleFavorite: (skillId: String) -> Unit,
  onOpenControllerConfigForSkill: (skillName: String) -> Unit,
) {
  val catalogByName = remember(catalogItems) {
    catalogItems.associateBy { it.name.lowercase() }
  }
  val catalogByRepo = remember(catalogItems) {
    catalogItems.associateBy { it.repoId }
  }

  // Live Posture Header
  SkillsCard(pal = pal) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "AKTUELLE HALTUNG: ${postureLabelDe(currentPosture)}",
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Black,
      )
      SkillsBadge(
        pal = pal,
        text = if (liveDuckConnected) "● BEREIT" else "○ OFFLINE",
        bg = if (liveDuckConnected) pal.mint else pal.accent4,
      )
    }
    Text(
      text = "Skills prüfen live die aktuelle Haltung (z. B. werden Sitz-Skills gesperrt, solange die Ente steht).",
      color = pal.subInk,
      fontSize = 11.sp,
    )
  }

  val favList = skills.filter { it.skillId in favorites || (it.repoId != null && it.repoId in favorites) }
  val basicMoveList = skills.filter { isBasicMotionSkill(it.skillId) }
  val emotionList = skills.filter { isEmotionSkill(it.skillId) }
  val communityAndCustomList = skills.filter { !isBasicMotionSkill(it.skillId) && !isEmotionSkill(it.skillId) }

  if (favList.isNotEmpty()) {
    SkillControlGroupCard(
      pal = pal,
      title = "★ FAVORITEN",
      skills = favList,
      catalogByName = catalogByName,
      catalogByRepo = catalogByRepo,
      favorites = favorites,
      liveDuckConnected = liveDuckConnected,
      currentPosture = currentPosture,
      onExecuteSkill = onExecuteSkill,
      onToggleFavorite = onToggleFavorite,
      onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
    )
  }

  if (basicMoveList.isNotEmpty()) {
    SkillControlGroupCard(
      pal = pal,
      title = "🦾 GRUNDBEWEGUNGEN & GREIFEN",
      skills = basicMoveList,
      catalogByName = catalogByName,
      catalogByRepo = catalogByRepo,
      favorites = favorites,
      liveDuckConnected = liveDuckConnected,
      currentPosture = currentPosture,
      onExecuteSkill = onExecuteSkill,
      onToggleFavorite = onToggleFavorite,
      onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
    )
  }

  if (emotionList.isNotEmpty()) {
    SkillControlGroupCard(
      pal = pal,
      title = "🎭 EMOTIONEN",
      skills = emotionList,
      catalogByName = catalogByName,
      catalogByRepo = catalogByRepo,
      favorites = favorites,
      liveDuckConnected = liveDuckConnected,
      currentPosture = currentPosture,
      onExecuteSkill = onExecuteSkill,
      onToggleFavorite = onToggleFavorite,
      onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
    )
  }

  if (communityAndCustomList.isNotEmpty()) {
    SkillControlGroupCard(
      pal = pal,
      title = "🌐 COMMUNITY & EIGENE SKILLS",
      skills = communityAndCustomList,
      catalogByName = catalogByName,
      catalogByRepo = catalogByRepo,
      favorites = favorites,
      liveDuckConnected = liveDuckConnected,
      currentPosture = currentPosture,
      onExecuteSkill = onExecuteSkill,
      onToggleFavorite = onToggleFavorite,
      onOpenControllerConfigForSkill = onOpenControllerConfigForSkill,
    )
  }
}

@Composable
private fun SkillControlGroupCard(
  pal: SkillsPalette,
  title: String,
  skills: List<InstalledSkillRecord>,
  catalogByName: Map<String, SkillCatalogItem>,
  catalogByRepo: Map<String, SkillCatalogItem>,
  favorites: Set<String>,
  liveDuckConnected: Boolean,
  currentPosture: Posture,
  onExecuteSkill: (skill: InstalledSkillRecord, command: List<Double>?) -> Unit,
  onToggleFavorite: (skillId: String) -> Unit,
  onOpenControllerConfigForSkill: (skillName: String) -> Unit,
) {
  SkillsCard(pal = pal) {
    Text(text = title, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Black)

    skills.forEach { skill ->
      val manifest = (skill.repoId?.let { catalogByRepo[it] } ?: catalogByName[skill.name.lowercase()])?.manifest
      val postureError = postureBlockReason(skill.entryPose, currentPosture)
      val isFav = skill.skillId in favorites || (skill.repoId != null && skill.repoId in favorites)

      // Targetable aim coordinates for object-grasp-v2 or any skill with commandMin/commandMax (P2.1 bounds guarded!)
      val rawCmdMin = manifest?.commandMin ?: if (skill.skillId.contains("grasp", ignoreCase = true)) listOf(0.05, -0.10, 0.0) else null
      val rawCmdMax = manifest?.commandMax ?: if (skill.skillId.contains("grasp", ignoreCase = true)) listOf(0.22, 0.10, 0.12) else null
      val validBounds = rawCmdMin != null && rawCmdMax != null && rawCmdMin.isNotEmpty() && rawCmdMax.size >= rawCmdMin.size
      val cmdMin = if (validBounds) rawCmdMin else null
      val cmdMax = if (validBounds) rawCmdMax else null
      val cmdDimCount = if (cmdMin != null && cmdMax != null) minOf(cmdMin.size, cmdMax.size) else 0
      val cmdDefaults = manifest?.commandDefault?.takeIf { it.isNotEmpty() }
        ?: if (cmdMin != null && cmdMax != null && cmdDimCount > 0) (0 until cmdDimCount).map { (cmdMin[it] + cmdMax[it]) / 2.0 } else null

      var xInput by remember(skill.skillId) { mutableStateOf(cmdDefaults?.getOrNull(0)?.let { formatCoord(it) } ?: "0.12") }
      var yInput by remember(skill.skillId) { mutableStateOf(cmdDefaults?.getOrNull(1)?.let { formatCoord(it) } ?: "0.00") }
      var zInput by remember(skill.skillId) { mutableStateOf(cmdDefaults?.getOrNull(2)?.let { formatCoord(it) } ?: "0.02") }

      val parsedAimCommand: List<Double>? = if (cmdMin != null && cmdMax != null && cmdDimCount > 0) {
        val raw = listOfNotNull(
          if (cmdDimCount >= 1) xInput.replace(',', '.').toDoubleOrNull() else null,
          if (cmdDimCount >= 2) yInput.replace(',', '.').toDoubleOrNull() else null,
          if (cmdDimCount >= 3) zInput.replace(',', '.').toDoubleOrNull() else null,
        )
        if (raw.size == cmdDimCount) raw else emptyList()
      } else null

      val aimValidation = if (cmdMin != null && cmdMax != null && parsedAimCommand != null) {
        SkillSecurityValidator.validateAimCommand(parsedAimCommand, cmdMin.take(cmdDimCount), cmdMax.take(cmdDimCount))
      } else null

      val canRun = liveDuckConnected && postureError == null && (aimValidation == null || aimValidation.ok)

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("skill_ctrl_${skill.skillId}")
          .background(pal.bg, RoundedCornerShape(9.dp))
          .border(2.dp, if (postureError != null) pal.stop else pal.ink, RoundedCornerShape(9.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(text = skill.name, color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Black)
            Text(
              text = "${skill.origin.labelDe} · Pose: ${entryPoseLabelDe(skill.entryPose)} · API ${skill.modelApi}",
              color = pal.subInk,
              fontSize = 10.sp,
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            SkillsChip(
              pal = pal,
              text = if (isFav) "★" else "☆",
              selected = isFav,
              selectedBg = pal.accent4,
              selectedFg = pal.ink,
              onClick = { onToggleFavorite(skill.skillId) },
              tag = "skill_fav_${skill.skillId}",
            )
            SkillsChip(
              pal = pal,
              text = "🎮",
              selected = false,
              onClick = { onOpenControllerConfigForSkill(skill.skillId) },
              tag = "skill_pad_${skill.skillId}",
            )
          }
        }

        if (postureError != null) {
          Text(
            text = "⚠ $postureError",
            color = pal.stop,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
          )
        }

        // Targetable x / y / z parameter fields (within command_min..command_max, safely bounds-checked!)
        if (cmdMin != null && cmdMax != null && cmdMin.isNotEmpty() && cmdMax.isNotEmpty()) {
          Text(
            text = "Ziel-Koordinaten (erlaubter Bereich – kein automatisches Clamping):",
            color = pal.ink,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            if (cmdMin.size >= 1 && cmdMax.size >= 1) {
              CoordField(
                pal = pal,
                axis = "X (${formatCoord(cmdMin[0])}..${formatCoord(cmdMax[0])})",
                value = xInput,
                onValueChange = { xInput = it },
                modifier = Modifier.weight(1f),
              )
            }
            if (cmdMin.size >= 2 && cmdMax.size >= 2) {
              CoordField(
                pal = pal,
                axis = "Y (${formatCoord(cmdMin[1])}..${formatCoord(cmdMax[1])})",
                value = yInput,
                onValueChange = { yInput = it },
                modifier = Modifier.weight(1f),
              )
            }
            if (cmdMin.size >= 3 && cmdMax.size >= 3) {
              CoordField(
                pal = pal,
                axis = "Z (${formatCoord(cmdMin[2])}..${formatCoord(cmdMax[2])})",
                value = zInput,
                onValueChange = { zInput = it },
                modifier = Modifier.weight(1f),
              )
            }
          }
          if (aimValidation != null && !aimValidation.ok) {
            Text(
              text = "⚠ ${aimValidation.primaryMessageDe}",
              color = pal.stop,
              fontSize = 10.sp,
              fontWeight = FontWeight.Bold,
            )
          }
        }

        SkillsButton(
          pal = pal,
          text = if (canRun) "▶ Ausführen" else if (!liveDuckConnected) "Offline" else "Gesperrt",
          bg = pal.mint,
          fg = pal.ink,
          enabled = canRun,
          onClick = { onExecuteSkill(skill, parsedAimCommand) },
          modifier = Modifier.fillMaxWidth(),
          tag = "skill_run_${skill.skillId}",
        )
      }
    }
  }
}

@Composable
private fun CoordField(
  pal: SkillsPalette,
  axis: String,
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(text = axis, color = pal.subInk, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    OutlinedTextField(
      value = value,
      onValueChange = onValueChange,
      singleLine = true,
      textStyle = TextStyle(color = pal.ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace),
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = pal.ink,
        unfocusedBorderColor = pal.subInk,
        focusedContainerColor = pal.surface,
        unfocusedContainerColor = pal.surface,
      ),
    )
  }
}

// =================================================================================================
// Sub-Tab 2: Community-App-Store (Entdecken)
// =================================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkillsDiscoverTab(
  pal: SkillsPalette,
  catalogItems: List<SkillCatalogItem>,
  catalogLoading: Boolean,
  catalogError: String?,
  favorites: Set<String>,
  communityOptIn: Boolean,
  searchQuery: String,
  filter: DiscoverFilter,
  sortOrder: SkillSortOrder,
  onSearchQueryChange: (String) -> Unit,
  onRefreshCatalog: () -> Unit,
  onSelectFilter: (DiscoverFilter) -> Unit,
  onSelectSort: (SkillSortOrder) -> Unit,
  onToggleCommunityOptIn: (Boolean) -> Unit,
  onToggleFavorite: (String) -> Unit,
  onOpenDetail: (SkillCatalogItem) -> Unit,
) {
  val visibleItems = remember(catalogItems, searchQuery, filter, sortOrder, favorites) {
    val q = searchQuery.trim().lowercase()
    val filtered = catalogItems.filter { item ->
      val isFav = item.favorite || item.repoId in favorites || item.name in favorites
      val matchesQuery = q.isEmpty() ||
        item.name.lowercase().contains(q) ||
        item.repoId.lowercase().contains(q) ||
        item.author.lowercase().contains(q) ||
        item.descriptionDe.lowercase().contains(q)
      val matchesFilter = when (filter) {
        DiscoverFilter.ALL -> true
        DiscoverFilter.OFFICIAL -> item.origin == SkillOrigin.OFFICIAL
        DiscoverFilter.COMMUNITY -> item.origin == SkillOrigin.COMMUNITY
        DiscoverFilter.COMPATIBLE -> item.compatStatus == SkillCompatStatus.COMPATIBLE
        DiscoverFilter.FAVORITES -> isFav
      }
      matchesQuery && matchesFilter
    }
    when (sortOrder) {
      SkillSortOrder.POPULARITY -> filtered.sortedWith(
        compareByDescending<SkillCatalogItem> { (it.likes ?: -1) * 10 + (it.downloads ?: -1) }
          .thenBy { it.name.lowercase() }
      )
      SkillSortOrder.RECENT -> filtered.sortedWith(
        compareByDescending<SkillCatalogItem> { it.lastModified ?: "" }
          .thenBy { it.name.lowercase() }
      )
      SkillSortOrder.NAME -> filtered.sortedBy { it.name.lowercase() }
    }
  }

  SkillsCard(pal = pal) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        placeholder = { Text("Skills auf Hugging Face durchsuchen …", fontSize = 12.sp) },
        singleLine = true,
        textStyle = TextStyle(color = pal.ink, fontSize = 12.sp),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = pal.ink,
          unfocusedBorderColor = pal.subInk,
          focusedContainerColor = pal.bg,
          unfocusedContainerColor = pal.bg,
        ),
        modifier = Modifier
          .weight(1f)
          .testTag("skills_search_input"),
      )
      SkillsButton(
        pal = pal,
        text = if (catalogLoading) "…" else "↻ Laden",
        bg = pal.accent1,
        fg = pal.ink,
        enabled = !catalogLoading,
        onClick = onRefreshCatalog,
        tag = "skills_refresh_btn",
      )
    }

    // Filter-Chips
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      DiscoverFilter.entries.forEach { f ->
        SkillsChip(
          pal = pal,
          text = f.labelDe,
          selected = filter == f,
          selectedBg = pal.primary,
          selectedFg = pal.primaryFg,
          onClick = { onSelectFilter(f) },
          tag = "skills_filter_${f.name.lowercase()}",
        )
      }
    }

    // Sortierung + Community-Opt-In
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        SkillsChip(
          pal = pal,
          text = "🔥 Beliebt",
          selected = sortOrder == SkillSortOrder.POPULARITY,
          selectedBg = pal.accent4,
          selectedFg = pal.ink,
          onClick = { onSelectSort(SkillSortOrder.POPULARITY) },
        )
        SkillsChip(
          pal = pal,
          text = "🕒 Aktuell",
          selected = sortOrder == SkillSortOrder.RECENT,
          selectedBg = pal.accent3,
          selectedFg = pal.ink,
          onClick = { onSelectSort(SkillSortOrder.RECENT) },
        )
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = "Community:", color = pal.subInk, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(4.dp))
        Switch(
          checked = communityOptIn,
          onCheckedChange = onToggleCommunityOptIn,
          colors = SwitchDefaults.colors(
            checkedThumbColor = pal.ink,
            checkedTrackColor = pal.mint,
          ),
        )
      }
    }

    if (catalogLoading) {
      LinearProgressIndicator(
        color = pal.ink,
        trackColor = pal.bg,
        modifier = Modifier.fillMaxWidth(),
      )
    }

    if (!catalogError.isNullOrBlank()) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.stop.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
          .border(1.5.dp, pal.stop, RoundedCornerShape(8.dp))
          .padding(9.dp),
      ) {
        Text(
          text = "⚠ Katalog-Hinweis: $catalogError",
          color = pal.stop,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
      }
    }
  }

  if (visibleItems.isEmpty() && !catalogLoading) {
    SkillsCard(pal = pal) {
      Text(
        text = "Keine passenden Skills im Katalog gefunden. Tippe auf „↻ Laden“, um den Hugging-Face-Katalog zu aktualisieren.",
        color = pal.subInk,
        fontSize = 12.sp,
      )
    }
  } else {
    visibleItems.forEach { item ->
      val isFav = item.favorite || item.repoId in favorites || item.name in favorites
      SkillsCard(
        pal = pal,
        modifier = Modifier
          .testTag("skill_catalog_card_${item.name}")
          .clickable { onOpenDetail(item) },
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(text = item.name, color = pal.ink, fontSize = 13.sp, fontWeight = FontWeight.Black)
            Text(text = "${item.repoId} · von ${item.author}", color = pal.subInk, fontSize = 10.sp)
          }
          SkillsChip(
            pal = pal,
            text = if (isFav) "★" else "☆",
            selected = isFav,
            selectedBg = pal.accent4,
            selectedFg = pal.ink,
            onClick = { onToggleFavorite(item.name) },
          )
        }

        Text(
          text = item.descriptionDe,
          color = pal.ink,
          fontSize = 11.sp,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          SkillsBadge(
            pal = pal,
            text = if (item.origin == SkillOrigin.OFFICIAL) "✓ Offiziell" else "🌐 Community",
            bg = if (item.origin == SkillOrigin.OFFICIAL) pal.mint else pal.accent3,
          )
          SkillsBadge(
            pal = pal,
            text = item.compatStatus.labelDe,
            bg = compatBadgeColor(pal, item.compatStatus),
            fg = if (item.compatStatus == SkillCompatStatus.INCOMPATIBLE) Color.White else pal.ink,
          )
          SkillsBadge(
            pal = pal,
            text = hwVerificationLabel(item.hwVerification),
            bg = if (item.hwVerification == HardwareVerification.TESTED_ON_HARDWARE) pal.accent1 else pal.bg,
          )
        }

        Text(
          text = "Downloads: ${item.downloadsLabel()}  ·  Likes: ${item.likesLabel()}  ·  Lizenz: ${item.licenseLabel()}",
          color = pal.subInk,
          fontSize = 10.sp,
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SkillDetailOverlayModal(
  uiTheme: String,
  item: SkillCatalogItem,
  installedRecord: InstalledSkillRecord?,
  communityOptIn: Boolean,
  installProgress: InstallProgress?,
  liveDuckConnected: Boolean,
  currentPosture: Posture,
  onDismiss: () -> Unit,
  onToggleCommunityOptIn: (Boolean) -> Unit,
  onInstallSkill: (item: SkillCatalogItem, holdDurationS: Double?, command: List<Double>?) -> Unit,
  onUninstallSkill: (skillName: String) -> Unit,
  onExecuteSkill: (skill: InstalledSkillRecord, command: List<Double>?) -> Unit,
  onOpenControllerConfigForSkill: (skillName: String) -> Unit,
) {
  val pal = remember(uiTheme) { skillsPaletteFor(uiTheme) }
  val context = LocalContext.current
  val manifest = item.manifest
  var holdDurationS by remember(item.repoId) {
    mutableFloatStateOf((manifest?.holdSecondsDefault ?: 3.0).toFloat().coerceIn(0.5f, 30f))
  }
  val simulatorUrl = "https://huggingface.co/spaces/pollen-robotics/microduck-simulator?policy=${Uri.encode(item.repoId)}"

  Box(
    modifier = Modifier
      .fillMaxSize()
      .testTag("skill_detail_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    // Separate backdrop Box (NEVER .clickable(enabled = false) on Card Column!)
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.62f))
        .clickable(onClick = onDismiss),
    )

    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .padding(horizontal = 12.dp, vertical = 14.dp)
        .fillMaxWidth()
        .widthIn(max = 480.dp)
        .heightIn(max = 600.dp)
        .padding(end = 5.dp, bottom = 5.dp)
        .drawBehind {
          val off = 5.dp.toPx()
          val r = pal.radius.toPx()
          drawRoundRect(
            color = pal.shadow,
            topLeft = Offset(off, off),
            size = size,
            cornerRadius = CornerRadius(r, r),
          )
        }
        .background(pal.bg, shape)
        .border(3.dp, pal.ink, shape)
        .verticalScroll(rememberScrollState())
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(text = item.name, color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.Black)
          Text(text = item.repoId, color = pal.subInk, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        SkillsChip(
          pal = pal,
          text = "✕",
          selected = false,
          onClick = onDismiss,
          tag = "skill_detail_close_btn",
        )
      }

      Text(text = item.descriptionDe, color = pal.ink, fontSize = 12.sp, lineHeight = 17.sp)

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        SkillsBadge(pal = pal, text = item.origin.labelDe, bg = if (item.origin == SkillOrigin.OFFICIAL) pal.mint else pal.accent3)
        SkillsBadge(
          pal = pal,
          text = hwVerificationLabel(item.hwVerification),
          bg = if (item.hwVerification == HardwareVerification.TESTED_ON_HARDWARE) pal.accent1 else pal.accent4,
        )
        SkillsBadge(
          pal = pal,
          text = item.compatStatus.labelDe,
          bg = compatBadgeColor(pal, item.compatStatus),
          fg = if (item.compatStatus == SkillCompatStatus.INCOMPATIBLE) Color.White else pal.ink,
        )
      }

      // Technische Metadaten (ehrlich „Nicht angegeben“, wenn fehlend)
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.surface, RoundedCornerShape(8.dp))
          .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(text = "Herkunft / Autor: ${item.author}", color = pal.ink, fontSize = 11.sp)
        Text(text = "Lizenz: ${item.licenseLabel()}", color = pal.ink, fontSize = 11.sp)
        Text(
          text = "Revision-SHA: ${item.sha?.take(16) ?: "Nicht angegeben"}",
          color = pal.subInk,
          fontSize = 10.sp,
          fontFamily = FontFamily.Monospace,
        )
        Text(
          text = "Tensor & API: ${if (manifest != null) "${manifest.obsDim}→${manifest.actionDim} · model_api ${manifest.modelApi}" else "Nicht angegeben"}",
          color = pal.ink,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
        Text(
          text = "Startpose (entry_pose): ${manifest?.entryPose?.let { entryPoseLabelDe(it) } ?: "Nicht angegeben"}",
          color = pal.ink,
          fontSize = 11.sp,
        )
        Text(
          text = "Downloads: ${item.downloadsLabel()} · Likes: ${item.likesLabel()}",
          color = pal.subInk,
          fontSize = 10.sp,
        )
        Text(
          text = "Prüfergebnis: ${item.compatReasonDe}",
          color = pal.subInk,
          fontSize = 10.sp,
        )
      }

      if (item.hasForbiddenFiles) {
        Text(
          text = "🛡 Sicherheit: ${item.forbiddenFiles.size} nicht erlaubte Datei(en) im Repository werden strikt ignoriert.",
          color = pal.stop,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
      }

      // Community-Opt-In-Schalter
      if (item.origin == SkillOrigin.COMMUNITY) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(pal.accent4.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
            .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "Community-Skills erlauben (Opt-In)",
            color = pal.ink,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
          )
          Switch(
            checked = communityOptIn,
            onCheckedChange = onToggleCommunityOptIn,
            colors = SwitchDefaults.colors(
              checkedThumbColor = pal.ink,
              checkedTrackColor = pal.mint,
            ),
          )
        }
      }

      // Haltedauer für perpetual Skills
      if (manifest?.kind == "perpetual") {
        Column(modifier = Modifier.fillMaxWidth()) {
          Text(
            text = "Haltedauer (Dauer-Skill): ${String.format(Locale.GERMAN, "%.1f s", holdDurationS)}",
            color = pal.ink,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
          )
          Slider(
            value = holdDurationS,
            onValueChange = { holdDurationS = it },
            valueRange = 0.5f..30f,
            colors = SliderDefaults.colors(
              thumbColor = pal.ink,
              activeTrackColor = pal.accent1,
            ),
          )
        }
      }

      // Live 12-Schritte-Installationsfortschritt
      if (installProgress != null) {
        InstallProgressBanner(pal = pal, progress = installProgress)
      }

      // In Pollen Browser Simulator testen (safe preview before installing on real hardware)
      SkillsButton(
        pal = pal,
        text = "🧪 In Pollen Simulator testen",
        bg = pal.accent3,
        fg = pal.ink,
        onClick = {
          runCatching {
            val intent = AndroidIntent(AndroidIntent.ACTION_VIEW, Uri.parse(simulatorUrl)).apply {
              addFlags(AndroidIntent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
          }
        },
        modifier = Modifier.fillMaxWidth(),
        tag = "skill_detail_simulator_btn",
      )

      // Aktionen: Installieren / Testen / Controller zuweisen / Entfernen
      val canInstall = liveDuckConnected &&
        (item.compatStatus == SkillCompatStatus.COMPATIBLE ||
          (item.compatStatus == SkillCompatStatus.NEEDS_COMMUNITY_OPT_IN && communityOptIn))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (installedRecord == null) {
          SkillsButton(
            pal = pal,
            text = "⬇ Installieren",
            bg = pal.mint,
            fg = pal.ink,
            enabled = canInstall && installProgress == null,
            onClick = {
              onInstallSkill(
                item,
                if (manifest?.kind == "perpetual") holdDurationS.toDouble() else null,
                manifest?.commandDefault?.takeIf { it.isNotEmpty() },
              )
            },
            modifier = Modifier.weight(1f),
            tag = "skill_detail_install_btn",
          )
        } else {
          val postureErr = postureBlockReason(installedRecord.entryPose, currentPosture)
          SkillsButton(
            pal = pal,
            text = "▶ Testen",
            bg = pal.mint,
            fg = pal.ink,
            enabled = liveDuckConnected && postureErr == null,
            onClick = {
              onExecuteSkill(installedRecord, manifest?.commandDefault?.takeIf { it.isNotEmpty() })
            },
            modifier = Modifier.weight(1f),
            tag = "skill_detail_test_btn",
          )
          SkillsButton(
            pal = pal,
            text = "🎮 Controller",
            bg = pal.accent1,
            fg = pal.ink,
            onClick = { onOpenControllerConfigForSkill(installedRecord.skillId) },
            modifier = Modifier.weight(1f),
          )
          SkillsButton(
            pal = pal,
            text = "🗑 Entfernen",
            bg = pal.stop,
            fg = Color.White,
            onClick = { onUninstallSkill(installedRecord.skillId) },
            modifier = Modifier.weight(1f),
          )
        }
      }
    }
  }
}

// =================================================================================================
// Sub-Tab 3: Installierte Skills
// =================================================================================================

@Composable
private fun SkillsInstalledTab(
  pal: SkillsPalette,
  installedSkills: List<InstalledSkillRecord>,
  builtInSkills: List<String>,
  favorites: Set<String>,
  liveDuckConnected: Boolean,
  currentPosture: Posture,
  onExecuteSkill: (skill: InstalledSkillRecord, command: List<Double>?) -> Unit,
  onUninstallSkill: (skillName: String) -> Unit,
  onToggleFavorite: (skillId: String) -> Unit,
  onOpenControllerConfigForSkill: (skillName: String) -> Unit,
) {
  SkillsCard(pal = pal) {
    Text(
      text = "INSTALLIERTE COMMUNITY- & EIGENE SKILLS (${installedSkills.size})",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )
    if (installedSkills.isEmpty()) {
      Text(
        text = "Noch keine zusätzlichen Skills auf dieser Ente installiert. Entdecke neue Tricks im Tab „Entdecken“ oder importiere eine eigene .onnx-Policy.",
        color = pal.subInk,
        fontSize = 11.sp,
      )
    } else {
      installedSkills.forEach { rec ->
        val isFav = rec.skillId in favorites
        val postureErr = postureBlockReason(rec.entryPose, currentPosture)
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(pal.bg, RoundedCornerShape(9.dp))
            .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
            .padding(9.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(text = rec.name, color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Black)
              Text(
                text = "${rec.origin.labelDe} · Pose: ${entryPoseLabelDe(rec.entryPose)} · API ${rec.modelApi}",
                color = pal.subInk,
                fontSize = 10.sp,
              )
              rec.onnxSha256?.let { sha ->
                Text(
                  text = "SHA-256: ${sha.take(16)}…",
                  color = pal.subInk,
                  fontSize = 9.sp,
                  fontFamily = FontFamily.Monospace,
                )
              }
            }
            SkillsChip(
              pal = pal,
              text = if (isFav) "★" else "☆",
              selected = isFav,
              selectedBg = pal.accent4,
              selectedFg = pal.ink,
              onClick = { onToggleFavorite(rec.skillId) },
            )
          }
          if (postureErr != null) {
            Text(text = "⚠ $postureErr", color = pal.stop, fontSize = 10.sp, fontWeight = FontWeight.Bold)
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            SkillsButton(
              pal = pal,
              text = "▶ Starten",
              bg = pal.mint,
              fg = pal.ink,
              enabled = liveDuckConnected && postureErr == null,
              onClick = { onExecuteSkill(rec, null) },
              modifier = Modifier.weight(1f),
            )
            SkillsButton(
              pal = pal,
              text = "🎮 Taste",
              bg = pal.accent1,
              fg = pal.ink,
              onClick = { onOpenControllerConfigForSkill(rec.skillId) },
              modifier = Modifier.weight(1f),
            )
            SkillsButton(
              pal = pal,
              text = "🗑 Entfernen",
              bg = pal.stop,
              fg = Color.White,
              onClick = { onUninstallSkill(rec.skillId) },
              modifier = Modifier.weight(1f),
            )
          }
        }
      }
    }
  }

  if (builtInSkills.isNotEmpty()) {
    SkillsCard(pal = pal, bgColor = pal.bg) {
      Text(
        text = "VORINSTALLIERTE FIRMWARE-SKILLS (${builtInSkills.size})",
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Black,
      )
      Text(
        text = builtInSkills.joinToString(" · "),
        color = pal.subInk,
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
      )
    }
  }
}

// =================================================================================================
// Sub-Tab 4: Eigene Skills (ONNX-Import) & Visueller Ablaufeditor
// =================================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkillsCustomAndBuilderTab(
  pal: SkillsPalette,
  customSequences: List<CustomTrickSequence>,
  activeSequenceId: String?,
  liveDuckConnected: Boolean,
  onImportLocalOnnx: () -> Unit,
  onImportFromHfRepo: (repoId: String) -> Unit,
  onSaveSequence: (CustomTrickSequence) -> Unit,
  onSaveUnifiedTrick: ((sequence: CustomTrickSequence, voiceTrigger: String, padButton: String?) -> Unit)? = null,
  onDeleteSequence: (sequenceId: String) -> Unit,
  onRunSequence: (CustomTrickSequence) -> Unit,
  onStopSequence: () -> Unit,
) {
  var hfRepoInput by remember { mutableStateOf("") }
  var hfRepoError by remember { mutableStateOf<String?>(null) }

  // Sequence editor state (survives configuration changes via rememberSaveable)
  var editingSeqId by rememberSaveable { mutableStateOf("") }
  var seqName by rememberSaveable { mutableStateOf("Mein Ablauf") }
  var voiceTrigger by rememberSaveable { mutableStateOf("") }
  var repeatCount by rememberSaveable { mutableIntStateOf(1) }
  val steps = remember {
    mutableStateListOf(
      SequenceStep("head_tilt", "Kopf schräg", 800),
      SequenceStep("nod", "Nicken", 700),
      SequenceStep("quack", "Quaken", 500),
    )
  }

  val totalMs = steps.sumOf { it.durationMs } * repeatCount
  val durationExceeded = totalMs > VisualSequenceEditorStore.MAX_TOTAL_DURATION_MS
  val canSaveSequence = seqName.trim().length >= 2 &&
    steps.isNotEmpty() &&
    steps.size <= VisualSequenceEditorStore.MAX_STEPS &&
    !durationExceeded

  // 1. ONNX-Import-Assistent
  SkillsCard(pal = pal) {
    Text(
      text = "ONNX-IMPORT-ASSISTENT (EIGENE POLICIES)",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(pal.bg, RoundedCornerShape(8.dp))
        .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
        .padding(9.dp),
      verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      Text(
        text = "🛡 Sicherheits- & Kompatibilitätsprüfung vor jedem Import:",
        color = pal.ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.ExtraBold,
      )
      Text(
        text = "• Nur .onnx (max. 25 MiB) mit float32-Tensoren (61→14) oder (65→15 / mouth-v1).",
        color = pal.subInk,
        fontSize = 10.sp,
      )
      Text(
        text = "• Automatischer 3-Pass-ONNX-Smoke-Test prüft endliche Werte & Reaktion. Python-/PyTorch-Dateien (.py, .pt, .pkl, .sh) werden strikt abgelehnt.",
        color = pal.subInk,
        fontSize = 10.sp,
      )
    }

    SkillsButton(
      pal = pal,
      text = "📂 Lokale .onnx / Paket importieren (Android SAF)",
      bg = pal.primary,
      fg = pal.primaryFg,
      onClick = onImportLocalOnnx,
      modifier = Modifier.fillMaxWidth(),
      tag = "skills_import_saf_btn",
    )

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      OutlinedTextField(
        value = hfRepoInput,
        onValueChange = {
          hfRepoInput = it
          hfRepoError = null
        },
        placeholder = { Text("benutzer/mein-microduck-skill", fontSize = 12.sp) },
        singleLine = true,
        textStyle = TextStyle(color = pal.ink, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = pal.ink,
          unfocusedBorderColor = pal.subInk,
          focusedContainerColor = pal.bg,
          unfocusedContainerColor = pal.bg,
        ),
        modifier = Modifier
          .weight(1f)
          .testTag("skills_import_hf_input"),
      )
      SkillsButton(
        pal = pal,
        text = "🔗 HF-Repo laden",
        bg = pal.accent1,
        fg = pal.ink,
        onClick = {
          val trimmed = hfRepoInput.trim()
          if (!SkillSecurityValidator.isValidRepoId(trimmed)) {
            hfRepoError = "Bitte gültiges Format „autor/repository“ eingeben."
          } else {
            hfRepoError = null
            onImportFromHfRepo(trimmed)
          }
        },
        tag = "skills_import_hf_btn",
      )
    }
    if (hfRepoError != null) {
      Text(text = "⚠ $hfRepoError", color = pal.stop, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
  }

  // 2. Visueller Ablaufeditor (ohne Training!)
  SkillsCard(pal = pal) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "✨ VISUELLER ABLAUFEDITOR (OHNE TRAINING)",
        color = pal.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier.weight(1f),
      )
      SkillsBadge(pal = pal, text = "Lokal orchestriert · App-Verbindung nötig", bg = pal.accent4)
    }

    // Gespeicherte Abläufe + Vorlage „Professor“
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      SkillsButton(
        pal = pal,
        text = "🎓 Vorlage „Professor“ laden",
        bg = pal.accent3,
        fg = pal.ink,
        onClick = {
          val prof = VisualSequenceEditorStore.defaultProfessorTemplate()
          editingSeqId = prof.id
          seqName = prof.name
          if (voiceTrigger.isBlank()) voiceTrigger = "Professor"
          repeatCount = prof.repeatCount
          steps.clear()
          steps.addAll(prof.steps)
        },
        modifier = Modifier.weight(1f),
        tag = "seq_load_professor_btn",
      )
      if (activeSequenceId != null) {
        SkillsButton(
          pal = pal,
          text = "■ Abbrechen",
          bg = pal.stop,
          fg = Color.White,
          onClick = onStopSequence,
          tag = "seq_stop_active_btn",
        )
      }
    }

    customSequences.forEach { seq ->
      val isRunning = seq.id == activeSequenceId
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("seq_card_${seq.id}")
          .background(if (isRunning) pal.mint.copy(alpha = 0.25f) else pal.bg, RoundedCornerShape(9.dp))
          .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(text = seq.name, color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Black)
            Text(
              text = "${seq.steps.size} Schritte · ${seq.repeatCount}× · ${String.format(Locale.GERMAN, "%.1f s", seq.totalDurationMs / 1000.0)} · Lokal orchestriert",
              color = pal.subInk,
              fontSize = 10.sp,
            )
          }
          if (isRunning) {
            SkillsBadge(pal = pal, text = "● LÄUFT", bg = pal.mint)
          }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          if (isRunning) {
            SkillsButton(
              pal = pal,
              text = "■ Abbrechen",
              bg = pal.stop,
              fg = Color.White,
              onClick = onStopSequence,
              modifier = Modifier.weight(1f),
            )
          } else {
            SkillsButton(
              pal = pal,
              text = "▶ Ausführen",
              bg = pal.mint,
              fg = pal.ink,
              enabled = liveDuckConnected,
              onClick = { onRunSequence(seq) },
              modifier = Modifier.weight(1f),
            )
          }
          SkillsButton(
            pal = pal,
            text = "✏ Bearbeiten",
            bg = pal.surface,
            fg = pal.ink,
            onClick = {
              editingSeqId = seq.id
              seqName = seq.name
              repeatCount = seq.repeatCount
              steps.clear()
              steps.addAll(seq.steps)
            },
          )
          SkillsButton(
            pal = pal,
            text = "🗑",
            bg = pal.stop,
            fg = Color.White,
            onClick = { onDeleteSequence(seq.id) },
          )
        }
      }
    }

    // Editor-Formular
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(pal.bg, RoundedCornerShape(9.dp))
        .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
        .padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = "ABLAUF ZUSAMMENSTELLEN (MAX. ${VisualSequenceEditorStore.MAX_STEPS} SCHRITTE / 20 s)",
        color = pal.ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.Black,
      )

      OutlinedTextField(
        value = seqName,
        onValueChange = { seqName = it },
        label = { Text("Name des Ablaufs", fontSize = 11.sp) },
        singleLine = true,
        textStyle = TextStyle(color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = pal.ink,
          unfocusedBorderColor = pal.subInk,
          focusedContainerColor = pal.surface,
          unfocusedContainerColor = pal.surface,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("seq_editor_name_input"),
      )

      OutlinedTextField(
        value = voiceTrigger,
        onValueChange = { voiceTrigger = it },
        label = { Text("🎙 Sprach-Triggerwort (optional, z. B. Professor)", fontSize = 11.sp) },
        placeholder = { Text("Sprich dieses Wort, um den Ablauf auszulösen", fontSize = 11.sp) },
        singleLine = true,
        textStyle = TextStyle(color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = pal.ink,
          unfocusedBorderColor = pal.subInk,
          focusedContainerColor = pal.surface,
          unfocusedContainerColor = pal.surface,
        ),
        modifier = Modifier
          .fillMaxWidth()
          .testTag("seq_voice_trigger_input"),
      )

      Text(text = "Schritt hinzufügen (Whitelist):", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        SEQUENCE_STEP_PRESETS.forEach { preset ->
          SkillsChip(
            pal = pal,
            text = "+ ${preset.labelDe}",
            selected = false,
            onClick = {
              if (steps.size < VisualSequenceEditorStore.MAX_STEPS) {
                steps.add(SequenceStep(preset.action, preset.labelDe, preset.defaultMs))
              }
            },
            tag = "seq_add_${preset.action}",
          )
        }
      }

      // Aktuelle Schritt-Liste
      if (steps.isEmpty()) {
        Text(text = "Noch keine Schritte hinzugefügt.", color = pal.subInk, fontSize = 11.sp)
      } else {
        steps.forEachIndexed { idx, step ->
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .background(pal.surface, RoundedCornerShape(7.dp))
              .border(1.5.dp, pal.ink, RoundedCornerShape(7.dp))
              .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "${idx + 1}. ${step.labelDe} (${step.durationMs} ms)",
              color = pal.ink,
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              SkillsChip(
                pal = pal,
                text = "−",
                selected = false,
                onClick = {
                  val nextMs = (step.durationMs - 200).coerceAtLeast(VisualSequenceEditorStore.MIN_STEP_DURATION_MS)
                  steps[idx] = step.copy(durationMs = nextMs)
                },
              )
              SkillsChip(
                pal = pal,
                text = "+",
                selected = false,
                onClick = {
                  val nextMs = (step.durationMs + 200).coerceAtMost(5000)
                  steps[idx] = step.copy(durationMs = nextMs)
                },
              )
              SkillsChip(
                pal = pal,
                text = "✕",
                selected = false,
                onClick = { steps.removeAt(idx) },
              )
            }
          }
        }
      }

      // Wiederholungen 1-3 + Gesamtdauer
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(text = "Wiederholungen:", color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
          for (r in 1..VisualSequenceEditorStore.MAX_REPEATS) {
            SkillsChip(
              pal = pal,
              text = "${r}×",
              selected = repeatCount == r,
              selectedBg = pal.accent1,
              selectedFg = pal.ink,
              onClick = { repeatCount = r },
              tag = "seq_repeat_$r",
            )
          }
        }
        SkillsBadge(
          pal = pal,
          text = String.format(Locale.GERMAN, "Dauer: %.1f s / 20 s", totalMs / 1000.0),
          bg = if (durationExceeded) pal.stop else pal.accent4,
          fg = if (durationExceeded) Color.White else pal.ink,
        )
      }

      if (durationExceeded) {
        Text(
          text = "⚠ Gesamtdauer überschreitet das Limit von 20 Sekunden – bitte Schritte oder Wiederholungen reduzieren.",
          color = pal.stop,
          fontSize = 10.sp,
          fontWeight = FontWeight.Bold,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        SkillsButton(
          pal = pal,
          text = "💾 Speichern",
          bg = pal.primary,
          fg = pal.primaryFg,
          enabled = canSaveSequence,
          onClick = {
            val id = editingSeqId.ifBlank { "seq_${UUID.randomUUID().toString().take(8)}" }
            val seq = CustomTrickSequence(
              id = id,
              name = seqName.trim(),
              steps = steps.toList(),
              repeatCount = repeatCount,
              requiresAppConnection = true,
            )
            if (onSaveUnifiedTrick != null) {
              onSaveUnifiedTrick(seq, voiceTrigger.trim(), null)
            } else {
              onSaveSequence(seq)
            }
            editingSeqId = ""
          },
          modifier = Modifier.weight(1f),
          tag = "seq_editor_save_btn",
        )
        SkillsButton(
          pal = pal,
          text = "▶ Testen",
          bg = pal.mint,
          fg = pal.ink,
          enabled = canSaveSequence && liveDuckConnected,
          onClick = {
            onRunSequence(
              CustomTrickSequence(
                id = editingSeqId.ifBlank { "preview_seq" },
                name = seqName.trim(),
                steps = steps.toList(),
                repeatCount = repeatCount,
                requiresAppConnection = true,
              )
            )
          },
          modifier = Modifier.weight(1f),
        )
        SkillsButton(
          pal = pal,
          text = "■ Stopp",
          bg = pal.stop,
          fg = Color.White,
          onClick = onStopSequence,
        )
      }
    }
  }
}

private fun isBasicMotionSkill(skillId: String): Boolean {
  val l = skillId.lowercase()
  return l == "sit_toggle" || l == "ground_pick" || l == "kick_left" || l == "kick_right" ||
    l.contains("grasp") || l.contains("pick")
}

private fun isEmotionSkill(skillId: String): Boolean {
  val l = skillId.lowercase()
  return l == "excited" || l == "yes" || l == "no" || l.contains("bow") || l.contains("greet")
}

private fun postureLabelDe(posture: Posture): String = when (posture) {
  Posture.STANDING -> "Stehend"
  Posture.SITTING -> "Sitzend"
  Posture.LYING -> "Liegend"
  Posture.FALLEN -> "Gefallen"
  Posture.DISABLED -> "Motoren aus"
  Posture.UNKNOWN -> "Unbekannt"
}

private fun entryPoseLabelDe(entryPose: String): String = when (entryPose.lowercase()) {
  "standing" -> "Stehend"
  "seated" -> "Sitzend"
  else -> entryPose
}

private fun postureBlockReason(entryPose: String, currentPosture: Posture): String? = when (currentPosture) {
  Posture.FALLEN, Posture.LYING, Posture.DISABLED, Posture.UNKNOWN ->
    "Unsichere/unbekannte Haltung (${postureLabelDe(currentPosture)}) – bitte Ente zuerst aufstellen."
  Posture.STANDING ->
    if (entryPose.equals("seated", ignoreCase = true)) {
      "Nur im Sitzen ausführbar (entry_pose=seated) – Ente steht aktuell."
    } else null
  Posture.SITTING ->
    if (entryPose.equals("standing", ignoreCase = true)) {
      "Erfordert stehende Haltung (entry_pose=standing) – Ente sitzt aktuell."
    } else null
}

private fun compatBadgeColor(pal: SkillsPalette, status: SkillCompatStatus): Color = when (status) {
  SkillCompatStatus.COMPATIBLE -> pal.mint
  SkillCompatStatus.NEEDS_COMMUNITY_OPT_IN -> pal.accent4
  SkillCompatStatus.NEEDS_FIRMWARE_UPDATE -> pal.accent4
  SkillCompatStatus.UNVERIFIED_NO_MANIFEST -> pal.accent3
  SkillCompatStatus.INCOMPATIBLE -> pal.stop
}

private fun hwVerificationLabel(v: HardwareVerification): String = when (v) {
  HardwareVerification.TESTED_ON_HARDWARE -> "✓ Hardware getestet"
  HardwareVerification.SIMULATION_ONLY -> "🧪 Simuliert"
  HardwareVerification.UNKNOWN -> "ℹ Nicht angegeben"
}

private fun formatCoord(v: Double): String = String.format(Locale.US, "%.2f", v)
