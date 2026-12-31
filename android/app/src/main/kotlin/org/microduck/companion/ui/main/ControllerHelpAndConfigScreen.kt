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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.microduck.companion.core.ControllerControlInfo
import org.microduck.companion.core.ControllerDpadMode
import org.microduck.companion.core.ControllerLayoutMode
import org.microduck.companion.core.ControllerProfile
import org.microduck.companion.core.ControllerSpecCatalog
import org.microduck.companion.core.ControllerViewMode
import org.microduck.companion.core.InstalledSkillRecord
import org.microduck.companion.core.PadButtonBinding
import org.microduck.companion.core.RobotCapabilityDiscovery
import kotlin.math.hypot

private data class CtrlPalette(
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

private fun ctrlPaletteFor(uiTheme: String): CtrlPalette =
  if (uiTheme.equals("sketchbook", ignoreCase = true)) {
    CtrlPalette(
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
    CtrlPalette(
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
private fun CtrlCard(
  pal: CtrlPalette,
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
private fun CtrlActionButton(
  pal: CtrlPalette,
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
      .padding(horizontal = 12.dp, vertical = 9.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = actualFg,
      fontSize = 12.sp,
      fontWeight = FontWeight.ExtraBold,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun CtrlPillChip(
  pal: CtrlPalette,
  text: String,
  selected: Boolean,
  selectedBg: Color = pal.primary,
  selectedFg: Color = pal.primaryFg,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  tag: String? = null,
) {
  val shape = RoundedCornerShape(8.dp)
  val bg = if (selected) selectedBg else pal.surface
  val fg = if (selected) selectedFg else pal.ink
  Box(
    modifier = modifier
      .then(if (tag != null) Modifier.testTag(tag) else Modifier)
      .clip(shape)
      .background(bg, shape)
      .border(if (selected) 2.5.dp else 1.5.dp, pal.ink, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = 10.dp, vertical = 7.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text,
      color = fg,
      fontSize = 11.sp,
      fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun CtrlBadge(
  pal: CtrlPalette,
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

private data class HotspotSpec(
  val controlId: String,
  val nx: Float,
  val ny: Float,
  val radius: Float = 0.095f,
)

private val FRONT_HOTSPOTS: List<HotspotSpec> = listOf(
  HotspotSpec("left_stick", 0.25f, 0.37f, 0.11f),
  HotspotSpec("dpad_up", 0.34f, 0.56f, 0.06f),
  HotspotSpec("dpad_down", 0.34f, 0.72f, 0.06f),
  HotspotSpec("dpad_left", 0.27f, 0.64f, 0.06f),
  HotspotSpec("dpad_right", 0.41f, 0.64f, 0.06f),
  HotspotSpec("select", 0.42f, 0.32f, 0.065f),
  HotspotSpec("start", 0.58f, 0.32f, 0.065f),
  HotspotSpec("home", 0.55f, 0.47f, 0.065f),
  HotspotSpec("right_stick", 0.63f, 0.62f, 0.11f),
  HotspotSpec("north", 0.76f, 0.27f, 0.065f),
  HotspotSpec("west", 0.69f, 0.37f, 0.065f),
  HotspotSpec("east", 0.83f, 0.37f, 0.065f),
  HotspotSpec("south", 0.76f, 0.47f, 0.065f),
)

private val TOP_HOTSPOTS: List<HotspotSpec> = listOf(
  HotspotSpec("lt", 0.22f, 0.34f, 0.13f),
  HotspotSpec("lb", 0.22f, 0.67f, 0.13f),
  HotspotSpec("sync", 0.42f, 0.50f, 0.09f),
  HotspotSpec("rb", 0.78f, 0.67f, 0.13f),
  HotspotSpec("rt", 0.78f, 0.34f, 0.13f),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControllerHelpAndConfigPanel(
  uiTheme: String,
  bindings: List<PadButtonBinding>,
  installedSkills: List<InstalledSkillRecord>,
  profiles: List<ControllerProfile>,
  activeDpadMode: ControllerDpadMode,
  isLiveModeFromRobot: Boolean,
  liveDuckConnected: Boolean,
  onSelectDpadMode: (ControllerDpadMode) -> Unit,
  onBindButton: (button: String, skill: String) -> Unit,
  onResetButton: (button: String) -> Unit,
  onResetAllButtons: () -> Unit,
  onRefreshBindings: () -> Unit,
  onApplyProfile: (ControllerProfile) -> Unit,
  onCreateProfile: (name: String) -> Unit,
  onDeleteProfile: (profileId: String) -> Unit,
  onTriggerCoordinatedGrab: () -> Unit,
  onTriggerOpenBeak: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { ctrlPaletteFor(uiTheme) }
  var selectedSubTab by remember { mutableIntStateOf(0) } // 0=help, 1=config, 2=guides
  var viewMode by remember { mutableStateOf(ControllerViewMode.FRONT) }
  var layoutMode by remember { mutableStateOf(ControllerLayoutMode.NINTENDO_PRO) }
  var selectedControlId by remember { mutableStateOf("east") }
  var guideQuery by remember { mutableStateOf("") }
  var expandedGuideIds by remember { mutableStateOf(setOf("pick_up_object")) }
  var newProfileName by remember { mutableStateOf("") }
  var bindingPickerButton by remember { mutableStateOf<String?>(null) }

  val bindingsByKey = remember(bindings) { bindings.associateBy { it.button.lowercase() } }
  val selectedControl = remember(selectedControlId) {
    ControllerSpecCatalog.controlById(selectedControlId) ?: ControllerSpecCatalog.controls.first()
  }

  val allAvailableSkills = remember(installedSkills) {
    (RobotCapabilityDiscovery.DEFAULT_BUILTIN_SKILLS + installedSkills.map { it.skillId })
      .filter { it.isNotBlank() }
      .distinct()
  }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Header + Sub-Tab-Umschalter
    CtrlCard(pal = pal, bgColor = pal.heroBg) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "CONTROLLER-ZENTRALE",
            color = pal.heroFg,
            fontSize = 15.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.6.sp,
          )
          Text(
            text = "Interaktive Tasten-Hilfe, 4 Bewegungsmodi, Belegung & Offline-Anleitungen",
            color = pal.heroFg.copy(alpha = 0.86f),
            fontSize = 11.sp,
          )
        }
        Spacer(Modifier.width(8.dp))
        CtrlBadge(
          pal = pal,
          text = if (liveDuckConnected) "● VERBUNDEN" else "ℹ OFFLINE",
          bg = if (liveDuckConnected) pal.mint else pal.accent4,
          fg = pal.ink,
        )
      }

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        CtrlPillChip(
          pal = pal,
          text = "🎮 Illustration & Modi",
          selected = selectedSubTab == 0,
          selectedBg = pal.accent1,
          selectedFg = pal.ink,
          onClick = { selectedSubTab = 0 },
          tag = "ctrl_subtab_help",
        )
        CtrlPillChip(
          pal = pal,
          text = "⚙ Tasten & Profile",
          selected = selectedSubTab == 1,
          selectedBg = pal.accent4,
          selectedFg = pal.ink,
          onClick = { selectedSubTab = 1 },
          tag = "ctrl_subtab_config",
        )
        CtrlPillChip(
          pal = pal,
          text = "📖 Wie funktioniert das?",
          selected = selectedSubTab == 2,
          selectedBg = pal.accent3,
          selectedFg = pal.ink,
          onClick = { selectedSubTab = 2 },
          tag = "ctrl_subtab_guides",
        )
      }
    }

    when (selectedSubTab) {
      0 -> ControllerIllustrationAndModesTab(
        pal = pal,
        viewMode = viewMode,
        layoutMode = layoutMode,
        selectedControl = selectedControl,
        bindingsByKey = bindingsByKey,
        activeDpadMode = activeDpadMode,
        isLiveModeFromRobot = isLiveModeFromRobot,
        liveDuckConnected = liveDuckConnected,
        onSelectViewMode = { viewMode = it },
        onSelectLayoutMode = { layoutMode = it },
        onSelectControlId = { id ->
          selectedControlId = id
          val ctrl = ControllerSpecCatalog.controlById(id)
          if (ctrl != null && viewMode != ControllerViewMode.DETAIL && ctrl.view != viewMode) {
            viewMode = ctrl.view
          }
        },
        onSelectDpadMode = onSelectDpadMode,
        onTriggerCoordinatedGrab = onTriggerCoordinatedGrab,
        onTriggerOpenBeak = onTriggerOpenBeak,
      )

      1 -> ControllerConfigAndProfilesTab(
        pal = pal,
        layoutMode = layoutMode,
        bindingsByKey = bindingsByKey,
        availableSkills = allAvailableSkills,
        profiles = profiles,
        liveDuckConnected = liveDuckConnected,
        bindingPickerButton = bindingPickerButton,
        newProfileName = newProfileName,
        onSelectLayoutMode = { layoutMode = it },
        onToggleBindingPicker = { btn ->
          bindingPickerButton = if (bindingPickerButton == btn) null else btn
        },
        onBindButton = { btn, skill ->
          onBindButton(btn, skill)
          bindingPickerButton = null
        },
        onResetButton = onResetButton,
        onResetAllButtons = onResetAllButtons,
        onRefreshBindings = onRefreshBindings,
        onApplyProfile = onApplyProfile,
        onNewProfileNameChange = { newProfileName = it },
        onCreateProfile = {
          val trimmed = newProfileName.trim()
          if (trimmed.isNotEmpty()) {
            onCreateProfile(trimmed)
            newProfileName = ""
          }
        },
        onDeleteProfile = onDeleteProfile,
      )

      2 -> ControllerGuidesTab(
        pal = pal,
        query = guideQuery,
        expandedIds = expandedGuideIds,
        onQueryChange = { guideQuery = it },
        onToggleGuide = { id ->
          expandedGuideIds = if (id in expandedGuideIds) expandedGuideIds - id else expandedGuideIds + id
        },
      )
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControllerIllustrationAndModesTab(
  pal: CtrlPalette,
  viewMode: ControllerViewMode,
  layoutMode: ControllerLayoutMode,
  selectedControl: ControllerControlInfo,
  bindingsByKey: Map<String, PadButtonBinding>,
  activeDpadMode: ControllerDpadMode,
  isLiveModeFromRobot: Boolean,
  liveDuckConnected: Boolean,
  onSelectViewMode: (ControllerViewMode) -> Unit,
  onSelectLayoutMode: (ControllerLayoutMode) -> Unit,
  onSelectControlId: (String) -> Unit,
  onSelectDpadMode: (ControllerDpadMode) -> Unit,
  onTriggerCoordinatedGrab: () -> Unit,
  onTriggerOpenBeak: () -> Unit,
) {
  // 1. View & Layout Switches + Native Canvas Controller Illustration
  CtrlCard(pal = pal) {
    Text(
      text = "INTERAKTIVE CONTROLLER-ANSICHT",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )

    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      CtrlPillChip(
        pal = pal,
        text = "Vorderansicht",
        selected = viewMode == ControllerViewMode.FRONT,
        onClick = { onSelectViewMode(ControllerViewMode.FRONT) },
        tag = "ctrl_view_front",
      )
      CtrlPillChip(
        pal = pal,
        text = "Oberseite (Schultern)",
        selected = viewMode == ControllerViewMode.TOP,
        onClick = { onSelectViewMode(ControllerViewMode.TOP) },
        tag = "ctrl_view_top",
      )
      CtrlPillChip(
        pal = pal,
        text = "Detail",
        selected = viewMode == ControllerViewMode.DETAIL,
        onClick = { onSelectViewMode(ControllerViewMode.DETAIL) },
        tag = "ctrl_view_detail",
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "Aufdruck:",
        color = pal.subInk,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
      )
      CtrlPillChip(
        pal = pal,
        text = "Nintendo (Pro)",
        selected = layoutMode == ControllerLayoutMode.NINTENDO_PRO,
        selectedBg = pal.accent3,
        selectedFg = pal.ink,
        onClick = { onSelectLayoutMode(ControllerLayoutMode.NINTENDO_PRO) },
        tag = "ctrl_layout_nintendo",
      )
      CtrlPillChip(
        pal = pal,
        text = "Xbox / padd",
        selected = layoutMode == ControllerLayoutMode.XBOX,
        selectedBg = pal.mint,
        selectedFg = pal.ink,
        onClick = { onSelectLayoutMode(ControllerLayoutMode.XBOX) },
        tag = "ctrl_layout_xbox",
      )
    }

    // Native Compose Canvas Illustration
    if (viewMode == ControllerViewMode.TOP) {
      ControllerTopCanvas(
        pal = pal,
        layoutMode = layoutMode,
        selectedControlId = selectedControl.id,
        onTapControl = onSelectControlId,
      )
    } else {
      ControllerFrontCanvas(
        pal = pal,
        layoutMode = layoutMode,
        selectedControlId = selectedControl.id,
        activeDpadMode = activeDpadMode,
        onTapControl = onSelectControlId,
      )
    }

    // Tappable accessible chips for EVERY ONE of the 18 controls (ctrl_btn_<id>)
    Text(
      text = "Taste direkt antippen (alle 18 Bedienelemente):",
      color = pal.subInk,
      fontSize = 11.sp,
      fontWeight = FontWeight.Bold,
    )

    val orderedControls = remember(viewMode) {
      val primary = ControllerSpecCatalog.controlsForView(viewMode)
      val rest = ControllerSpecCatalog.controls.filter { it !in primary }
      primary + rest
    }

    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      orderedControls.forEach { ctrl ->
        val isSel = ctrl.id == selectedControl.id
        val shortLabel = ctrl.labelFor(layoutMode)
          .replace(" (Schulter links)", "")
          .replace(" (Schulter rechts)", "")
          .replace(" (Trigger links)", "")
          .replace(" (Trigger rechts)", "")
          .replace(" (Oberseite)", "")
        CtrlPillChip(
          pal = pal,
          text = shortLabel,
          selected = isSel,
          selectedBg = if (ctrl.bindable) pal.accent1 else pal.accent4,
          selectedFg = pal.ink,
          onClick = { onSelectControlId(ctrl.id) },
          tag = "ctrl_btn_${ctrl.id}",
        )
      }
    }

    // Selected Control Detail Panel (ctrl_selected_detail)
    val liveBinding = bindingsByKey[selectedControl.logicalKey.lowercase()]
    val effectiveSkill = if (selectedControl.bindable) {
      liveBinding?.skill ?: selectedControl.defaultSkill
    } else {
      selectedControl.defaultSkill
    }
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .testTag("ctrl_selected_detail")
        .background(pal.bg, RoundedCornerShape(10.dp))
        .border(2.dp, pal.ink, RoundedCornerShape(10.dp))
        .padding(10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = selectedControl.titleDe,
          color = pal.ink,
          fontSize = 13.sp,
          fontWeight = FontWeight.Black,
          modifier = Modifier.weight(1f),
        )
        CtrlBadge(
          pal = pal,
          text = if (selectedControl.safetyProtected) "🔒 Geschützt" else "⚙ Belegbar",
          bg = if (selectedControl.safetyProtected) pal.accent4 else pal.mint,
          fg = pal.ink,
        )
      }

      Text(
        text = "Nintendo: ${selectedControl.nintendoLabel}  ·  Xbox: ${selectedControl.xboxLabel}  ·  padd: ${selectedControl.logicalKey}",
        color = pal.subInk,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Aktuelle Belegung:",
          color = pal.ink,
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
        )
        CtrlBadge(
          pal = pal,
          text = effectiveSkill.ifBlank { "Unbelegt (leer)" },
          bg = if (liveBinding?.missingSkill == true) pal.stop else pal.accent1,
          fg = if (liveBinding?.missingSkill == true) Color.White else pal.ink,
        )
        if (liveBinding?.overridden == true) {
          CtrlBadge(pal = pal, text = "Geändert", bg = pal.accent3, fg = pal.ink)
        }
      }

      DetailLine(pal = pal, label = "Kurzer Druck", value = selectedControl.shortPressDe)
      DetailLine(pal = pal, label = "Langer Druck", value = selectedControl.longPressDe)
      DetailLine(pal = pal, label = "Ausgangsposition", value = selectedControl.requiredPoseDe)
      DetailLine(pal = pal, label = "Kombinationen", value = selectedControl.combosDe)
    }
  }

  // 2. 4-Modi-Umschalter (Steuerkreuz)
  CtrlCard(pal = pal) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "4 BEWEGUNGSMODI (STEUERKREUZ)",
        color = pal.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier.weight(1f),
      )
      val isLive = isLiveModeFromRobot && liveDuckConnected
      CtrlBadge(
        pal = pal,
        text = if (isLive) "● LIVE" else "ℹ ERKLÄRUNG / SIMULATION",
        bg = if (isLive) pal.mint else pal.accent4,
        fg = pal.ink,
      )
    }

    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      CtrlPillChip(
        pal = pal,
        text = "◀ Gehen",
        selected = activeDpadMode == ControllerDpadMode.MOVE,
        selectedBg = pal.accent1,
        selectedFg = pal.ink,
        onClick = { onSelectDpadMode(ControllerDpadMode.MOVE) },
        tag = "ctrl_mode_move",
      )
      CtrlPillChip(
        pal = pal,
        text = "▲ Nur Kopf",
        selected = activeDpadMode == ControllerDpadMode.HEAD,
        selectedBg = pal.mint,
        selectedFg = pal.ink,
        onClick = { onSelectDpadMode(ControllerDpadMode.HEAD) },
        tag = "ctrl_mode_head",
      )
      CtrlPillChip(
        pal = pal,
        text = "▶ Gehen + Kopf",
        selected = activeDpadMode == ControllerDpadMode.HEAD_AND_MOVE,
        selectedBg = pal.accent4,
        selectedFg = pal.ink,
        onClick = { onSelectDpadMode(ControllerDpadMode.HEAD_AND_MOVE) },
        tag = "ctrl_mode_head_and_move",
      )
      CtrlPillChip(
        pal = pal,
        text = "▼ Körper + Kopf",
        selected = activeDpadMode == ControllerDpadMode.BODY_AND_HEAD,
        selectedBg = pal.accent3,
        selectedFg = pal.ink,
        onClick = { onSelectDpadMode(ControllerDpadMode.BODY_AND_HEAD) },
        tag = "ctrl_mode_body_and_head",
      )
    }

    Text(
      text = "${activeDpadMode.titleDe} — ${activeDpadMode.shortDe}",
      color = pal.ink,
      fontSize = 12.sp,
      fontWeight = FontWeight.ExtraBold,
    )
    Text(
      text = activeDpadMode.descriptionDe,
      color = pal.subInk,
      fontSize = 11.sp,
    )

    // Left Stick vs Right Stick Side-by-Side
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      StickLegendBox(
        pal = pal,
        title = "LINKER STICK",
        accent = pal.accent1,
        up = activeDpadMode.leftStickUpDe,
        down = activeDpadMode.leftStickDownDe,
        left = activeDpadMode.leftStickLeftDe,
        right = activeDpadMode.leftStickRightDe,
        modifier = Modifier.weight(1f),
      )
      StickLegendBox(
        pal = pal,
        title = "RECHTER STICK",
        accent = pal.accent3,
        up = activeDpadMode.rightStickUpDe,
        down = activeDpadMode.rightStickDownDe,
        left = activeDpadMode.rightStickLeftDe,
        right = activeDpadMode.rightStickRightDe,
        modifier = Modifier.weight(1f),
      )
    }

    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(6.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      CtrlBadge(
        pal = pal,
        text = if (activeDpadMode.bodyMoves) "Körper aktiv" else "Körper bleibt stehen",
        bg = if (activeDpadMode.bodyMoves) pal.accent4 else pal.bg,
      )
      CtrlBadge(
        pal = pal,
        text = if (activeDpadMode.headMoves) "Kopf direkt gesteuert" else "Kopf frei / Leerlauf",
        bg = if (activeDpadMode.headMoves) pal.mint else pal.bg,
      )
      CtrlBadge(
        pal = pal,
        text = "Pose: ${activeDpadMode.requiredPoseDe}",
        bg = pal.bg,
      )
    }

    if (activeDpadMode.imuNoteDe != null) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.accent4.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
          .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
      ) {
        Text(
          text = "🧭 PRO-CONTROLLER-IMU-HINWEIS",
          color = pal.ink,
          fontSize = 11.sp,
          fontWeight = FontWeight.Black,
        )
        Text(
          text = activeDpadMode.imuNoteDe,
          color = pal.ink,
          fontSize = 11.sp,
        )
      }
    }
  }

  // 3. Koordinierte Greif- & Schnabel-Schnellaktion
  CtrlCard(pal = pal, bgColor = pal.surface) {
    Text(
      text = "GREIFEN & SCHNABEL-SCHNELLAKTION",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )
    Text(
      text = "Ablauf: Gegenstand 8–12 cm vor die stehende Ente legen → „GREIFEN“ startet ground_pick (bückt sich, fasst mit dem Schnabel zu und steht geschlossen wieder auf). Zum Loslassen danach „SCHNABEL ÖFFNEN“ (oder am Controller ZL / ZR) drücken.",
      color = pal.subInk,
      fontSize = 11.sp,
    )
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      CtrlActionButton(
        pal = pal,
        text = "🦾 GREIFEN (ground_pick)",
        bg = pal.mint,
        fg = pal.ink,
        onClick = onTriggerCoordinatedGrab,
        modifier = Modifier.weight(1f),
        tag = "ctrl_action_grab",
      )
      CtrlActionButton(
        pal = pal,
        text = "👄 SCHNABEL ÖFFNEN",
        bg = pal.accent4,
        fg = pal.ink,
        onClick = onTriggerOpenBeak,
        modifier = Modifier.weight(1f),
        tag = "ctrl_action_open_beak",
      )
    }
    if (!liveDuckConnected) {
      Text(
        text = "Hinweis: Aktuell nicht live mit einer Ente verbunden — Aktionen werden im Offline-Modus nur simuliert oder erfordern Verbindung.",
        color = pal.subInk,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
      )
    }
  }
}

@Composable
private fun StickLegendBox(
  pal: CtrlPalette,
  title: String,
  accent: Color,
  up: String,
  down: String,
  left: String,
  right: String,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier
      .background(pal.bg, RoundedCornerShape(8.dp))
      .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
      .padding(8.dp),
    verticalArrangement = Arrangement.spacedBy(3.dp),
  ) {
    Box(
      modifier = Modifier
        .background(accent, RoundedCornerShape(5.dp))
        .border(1.dp, pal.ink, RoundedCornerShape(5.dp))
        .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
      Text(text = title, color = pal.ink, fontSize = 10.sp, fontWeight = FontWeight.Black)
    }
    Text(text = "↑ $up", color = pal.ink, fontSize = 10.sp, lineHeight = 13.sp)
    Text(text = "↓ $down", color = pal.ink, fontSize = 10.sp, lineHeight = 13.sp)
    Text(text = "← $left", color = pal.ink, fontSize = 10.sp, lineHeight = 13.sp)
    Text(text = "→ $right", color = pal.ink, fontSize = 10.sp, lineHeight = 13.sp)
  }
}

@Composable
private fun DetailLine(pal: CtrlPalette, label: String, value: String) {
  Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
    Text(
      text = "$label:",
      color = pal.ink,
      fontSize = 11.sp,
      fontWeight = FontWeight.ExtraBold,
    )
    Text(
      text = value,
      color = pal.subInk,
      fontSize = 11.sp,
      lineHeight = 15.sp,
    )
  }
}

@Composable
private fun ControllerFrontCanvas(
  pal: CtrlPalette,
  layoutMode: ControllerLayoutMode,
  selectedControlId: String,
  activeDpadMode: ControllerDpadMode,
  onTapControl: (String) -> Unit,
) {
  val bodyFill = Color(0xFF232136)
  val gripFill = Color(0xFF171525)
  val strokeInk = pal.ink
  val hiColor = pal.accent4
  val dpadHi = pal.accent1
  val stickLeftColor = if (activeDpadMode.bodyMoves) pal.accent1 else pal.mint
  val stickRightColor = if (activeDpadMode.headMoves) pal.mint else pal.accent3

  Box(
    modifier = Modifier
      .fillMaxWidth()
      .height(235.dp)
      .background(pal.bg, RoundedCornerShape(10.dp))
      .border(2.dp, pal.ink, RoundedCornerShape(10.dp))
      .padding(6.dp),
  ) {
    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(220.dp)
        .pointerInput(layoutMode) {
          detectTapGestures { offset ->
            val nx = offset.x / size.width.toFloat().coerceAtLeast(1f)
            val ny = offset.y / size.height.toFloat().coerceAtLeast(1f)
            val hit = FRONT_HOTSPOTS
              .map { h -> h to hypot((nx - h.nx).toDouble(), (ny - h.ny).toDouble()).toFloat() }
              .filter { (h, d) -> d <= h.radius * 1.35f }
              .minByOrNull { it.second }
              ?.first
            if (hit != null) onTapControl(hit.controlId)
          }
        },
    ) {
      val w = size.width
      val h = size.height

      // Shoulder hints on top
      drawRoundRect(
        color = Color(0xFF474366),
        topLeft = Offset(w * 0.14f, h * 0.06f),
        size = Size(w * 0.22f, h * 0.09f),
        cornerRadius = CornerRadius(14f, 14f),
      )
      drawRoundRect(
        color = strokeInk,
        topLeft = Offset(w * 0.14f, h * 0.06f),
        size = Size(w * 0.22f, h * 0.09f),
        cornerRadius = CornerRadius(14f, 14f),
        style = Stroke(width = 3f),
      )
      drawRoundRect(
        color = Color(0xFF474366),
        topLeft = Offset(w * 0.64f, h * 0.06f),
        size = Size(w * 0.22f, h * 0.09f),
        cornerRadius = CornerRadius(14f, 14f),
      )
      drawRoundRect(
        color = strokeInk,
        topLeft = Offset(w * 0.64f, h * 0.06f),
        size = Size(w * 0.22f, h * 0.09f),
        cornerRadius = CornerRadius(14f, 14f),
        style = Stroke(width = 3f),
      )

      // Ergonomic Switch Pro Controller silhouette path
      val silhouette = Path().apply {
        moveTo(w * 0.22f, h * 0.13f)
        lineTo(w * 0.78f, h * 0.13f)
        cubicTo(w * 0.89f, h * 0.14f, w * 0.94f, h * 0.34f, w * 0.93f, h * 0.62f)
        cubicTo(w * 0.92f, h * 0.86f, w * 0.85f, h * 0.94f, w * 0.77f, h * 0.92f)
        cubicTo(w * 0.70f, h * 0.90f, w * 0.66f, h * 0.77f, w * 0.60f, h * 0.74f)
        lineTo(w * 0.40f, h * 0.74f)
        cubicTo(w * 0.34f, h * 0.77f, w * 0.30f, h * 0.90f, w * 0.23f, h * 0.92f)
        cubicTo(w * 0.15f, h * 0.94f, w * 0.08f, h * 0.86f, w * 0.07f, h * 0.62f)
        cubicTo(w * 0.06f, h * 0.34f, w * 0.11f, h * 0.14f, w * 0.22f, h * 0.13f)
        close()
      }

      // Memphis offset shadow for controller
      drawPath(
        path = Path().apply {
          addPath(silhouette, Offset(6f, 6f))
        },
        color = strokeInk.copy(alpha = 0.25f),
      )
      drawPath(path = silhouette, color = bodyFill)
      drawPath(
        path = silhouette,
        color = strokeInk,
        style = Stroke(width = 5f, join = StrokeJoin.Round),
      )

      // Grip accents
      drawCircle(color = gripFill, radius = w * 0.055f, center = Offset(w * 0.17f, h * 0.76f))
      drawCircle(color = gripFill, radius = w * 0.055f, center = Offset(w * 0.83f, h * 0.76f))

      // 4 player LEDs at bottom center
      for (i in 0..3) {
        val ledColor = if (i == 0) pal.mint else Color(0xFF555170)
        drawCircle(
          color = ledColor,
          radius = 3.5f,
          center = Offset(w * (0.44f + i * 0.04f), h * 0.69f),
        )
      }

      // Left Joystick + dynamic mode arrows
      val lsCenter = Offset(w * 0.25f, h * 0.37f)
      val stickR = h * 0.125f
      val lsSel = selectedControlId == "left_stick"
      drawCircle(
        color = if (lsSel) hiColor else stickLeftColor.copy(alpha = 0.32f),
        radius = stickR * 1.28f,
        center = lsCenter,
      )
      drawCircle(color = Color(0xFF393654), radius = stickR, center = lsCenter)
      drawCircle(color = strokeInk, radius = stickR, center = lsCenter, style = Stroke(3.5f))
      drawCircle(color = Color(0xFF504B73), radius = stickR * 0.62f, center = lsCenter)
      drawStickArrows(
        center = lsCenter,
        radius = stickR * 1.48f,
        color = stickLeftColor,
        verticalActive = true,
        horizontalActive = true,
      )

      // Right Joystick + dynamic mode arrows
      val rsCenter = Offset(w * 0.63f, h * 0.62f)
      val rsSel = selectedControlId == "right_stick"
      val rightVertActive = activeDpadMode != ControllerDpadMode.MOVE
      drawCircle(
        color = if (rsSel) hiColor else stickRightColor.copy(alpha = 0.32f),
        radius = stickR * 1.28f,
        center = rsCenter,
      )
      drawCircle(color = Color(0xFF393654), radius = stickR, center = rsCenter)
      drawCircle(color = strokeInk, radius = stickR, center = rsCenter, style = Stroke(3.5f))
      drawCircle(color = Color(0xFF504B73), radius = stickR * 0.62f, center = rsCenter)
      drawStickArrows(
        center = rsCenter,
        radius = stickR * 1.48f,
        color = stickRightColor,
        verticalActive = rightVertActive,
        horizontalActive = true,
      )

      // Cross D-Pad with live activeDpadMode highlight
      val dpCenter = Offset(w * 0.34f, h * 0.64f)
      val armW = h * 0.085f
      val armL = h * 0.115f
      // Base cross
      drawRoundRect(
        color = Color(0xFF34314A),
        topLeft = Offset(dpCenter.x - armW / 2f, dpCenter.y - armL - armW / 2f),
        size = Size(armW, armL * 2f + armW),
        cornerRadius = CornerRadius(6f, 6f),
      )
      drawRoundRect(
        color = Color(0xFF34314A),
        topLeft = Offset(dpCenter.x - armL - armW / 2f, dpCenter.y - armW / 2f),
        size = Size(armL * 2f + armW, armW),
        cornerRadius = CornerRadius(6f, 6f),
      )
      // Highlight individual D-Pad arms (selected or active mode)
      fun drawDpadArm(dir: String, id: String, topLeft: Offset, sz: Size) {
        val activeModeMatch = activeDpadMode.dpadDirection == dir
        val isSel = selectedControlId == id
        val fill = when {
          isSel -> hiColor
          activeModeMatch -> dpadHi
          else -> Color(0xFF474366)
        }
        drawRoundRect(color = fill, topLeft = topLeft, size = sz, cornerRadius = CornerRadius(5f, 5f))
        drawRoundRect(color = strokeInk, topLeft = topLeft, size = sz, cornerRadius = CornerRadius(5f, 5f), style = Stroke(2.2f))
      }
      drawDpadArm("up", "dpad_up", Offset(dpCenter.x - armW / 2f, dpCenter.y - armL - armW / 2f), Size(armW, armL))
      drawDpadArm("down", "dpad_down", Offset(dpCenter.x - armW / 2f, dpCenter.y + armW / 2f), Size(armW, armL))
      drawDpadArm("left", "dpad_left", Offset(dpCenter.x - armL - armW / 2f, dpCenter.y - armW / 2f), Size(armL, armW))
      drawDpadArm("right", "dpad_right", Offset(dpCenter.x + armW / 2f, dpCenter.y - armW / 2f), Size(armL, armW))

      // Select (−), Start (+), Home (⌂)
      fun drawSmallCenterBtn(id: String, cx: Float, cy: Float, symbol: String) {
        val sel = selectedControlId == id
        val c = Offset(w * cx, h * cy)
        val r = h * 0.052f
        drawCircle(color = if (sel) hiColor else Color(0xFF534F73), radius = r, center = c)
        drawCircle(color = strokeInk, radius = r, center = c, style = Stroke(2.5f))
        if (symbol == "-") {
          drawLine(color = Color.White, start = Offset(c.x - r * 0.45f, c.y), end = Offset(c.x + r * 0.45f, c.y), strokeWidth = 3f, cap = StrokeCap.Round)
        } else if (symbol == "+") {
          drawLine(color = Color.White, start = Offset(c.x - r * 0.45f, c.y), end = Offset(c.x + r * 0.45f, c.y), strokeWidth = 3f, cap = StrokeCap.Round)
          drawLine(color = Color.White, start = Offset(c.x, c.y - r * 0.45f), end = Offset(c.x, c.y + r * 0.45f), strokeWidth = 3f, cap = StrokeCap.Round)
        } else {
          drawCircle(color = pal.accent4, radius = r * 0.42f, center = c)
        }
      }
      drawSmallCenterBtn("select", 0.42f, 0.32f, "-")
      drawSmallCenterBtn("start", 0.58f, 0.32f, "+")
      drawSmallCenterBtn("home", 0.55f, 0.47f, "H")

      // 4 Face Buttons (north, west, east, south)
      val faceSpec = listOf(
        Triple("north", Offset(w * 0.76f, h * 0.27f), pal.accent3),
        Triple("west", Offset(w * 0.69f, h * 0.37f), pal.accent1),
        Triple("east", Offset(w * 0.83f, h * 0.37f), pal.accent2),
        Triple("south", Offset(w * 0.76f, h * 0.47f), pal.mint),
      )
      val btnR = h * 0.068f
      for ((id, center, col) in faceSpec) {
        val sel = selectedControlId == id
        if (sel) {
          drawCircle(color = hiColor, radius = btnR * 1.38f, center = center)
        }
        drawCircle(color = col, radius = btnR, center = center)
        drawCircle(color = strokeInk, radius = btnR, center = center, style = Stroke(3f))
      }
    }

    // Crisp Compose Text labels overlay for the 4 Face Buttons so labels never blur on any DPI
    val faceLabels = if (layoutMode == ControllerLayoutMode.NINTENDO_PRO) {
      mapOf("north" to "X", "west" to "Y", "east" to "A", "south" to "B")
    } else {
      mapOf("north" to "Y", "west" to "X", "east" to "B", "south" to "A")
    }
    Row(
      modifier = Modifier
        .align(Alignment.TopEnd)
        .padding(top = 6.dp, end = 6.dp)
        .background(pal.surface.copy(alpha = 0.94f), RoundedCornerShape(6.dp))
        .border(1.5.dp, pal.ink, RoundedCornerShape(6.dp))
        .padding(horizontal = 6.dp, vertical = 3.dp),
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Text(
        text = "▲${faceLabels["north"]} ◀${faceLabels["west"]} ▶${faceLabels["east"]} ▼${faceLabels["south"]}",
        color = pal.ink,
        fontSize = 10.sp,
        fontWeight = FontWeight.Black,
      )
    }

    Box(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .padding(start = 6.dp, bottom = 4.dp)
        .background(pal.surface.copy(alpha = 0.94f), RoundedCornerShape(6.dp))
        .border(1.5.dp, pal.ink, RoundedCornerShape(6.dp))
        .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
      Text(
        text = "Modus: ${activeDpadMode.titleDe}",
        color = pal.ink,
        fontSize = 10.sp,
        fontWeight = FontWeight.ExtraBold,
      )
    }
  }
}

private fun DrawScope.drawStickArrows(
  center: Offset,
  radius: Float,
  color: Color,
  verticalActive: Boolean,
  horizontalActive: Boolean,
) {
  val stroke = 3.2f
  val tip = 6f
  if (verticalActive) {
    // Up
    val upEnd = Offset(center.x, center.y - radius)
    drawLine(color, Offset(center.x, center.y - radius * 0.72f), upEnd, stroke, StrokeCap.Round)
    drawLine(color, upEnd, Offset(upEnd.x - tip, upEnd.y + tip), stroke, StrokeCap.Round)
    drawLine(color, upEnd, Offset(upEnd.x + tip, upEnd.y + tip), stroke, StrokeCap.Round)
    // Down
    val downEnd = Offset(center.x, center.y + radius)
    drawLine(color, Offset(center.x, center.y + radius * 0.72f), downEnd, stroke, StrokeCap.Round)
    drawLine(color, downEnd, Offset(downEnd.x - tip, downEnd.y - tip), stroke, StrokeCap.Round)
    drawLine(color, downEnd, Offset(downEnd.x + tip, downEnd.y - tip), stroke, StrokeCap.Round)
  }
  if (horizontalActive) {
    // Left
    val leftEnd = Offset(center.x - radius, center.y)
    drawLine(color, Offset(center.x - radius * 0.72f, center.y), leftEnd, stroke, StrokeCap.Round)
    drawLine(color, leftEnd, Offset(leftEnd.x + tip, leftEnd.y - tip), stroke, StrokeCap.Round)
    drawLine(color, leftEnd, Offset(leftEnd.x + tip, leftEnd.y + tip), stroke, StrokeCap.Round)
    // Right
    val rightEnd = Offset(center.x + radius, center.y)
    drawLine(color, Offset(center.x + radius * 0.72f, center.y), rightEnd, stroke, StrokeCap.Round)
    drawLine(color, rightEnd, Offset(rightEnd.x - tip, rightEnd.y - tip), stroke, StrokeCap.Round)
    drawLine(color, rightEnd, Offset(rightEnd.x - tip, rightEnd.y + tip), stroke, StrokeCap.Round)
  }
}

@Composable
private fun ControllerTopCanvas(
  pal: CtrlPalette,
  layoutMode: ControllerLayoutMode,
  selectedControlId: String,
  onTapControl: (String) -> Unit,
) {
  val isNintendo = layoutMode == ControllerLayoutMode.NINTENDO_PRO
  val ltLabel = if (isNintendo) "ZL" else "LT"
  val lbLabel = if (isNintendo) "L" else "LB"
  val rbLabel = if (isNintendo) "R" else "RB"
  val rtLabel = if (isNintendo) "ZR" else "RT"

  Box(
    modifier = Modifier
      .fillMaxWidth()
      .height(185.dp)
      .background(pal.bg, RoundedCornerShape(10.dp))
      .border(2.dp, pal.ink, RoundedCornerShape(10.dp))
      .padding(8.dp),
  ) {
    Canvas(
      modifier = Modifier
        .fillMaxWidth()
        .height(168.dp)
        .pointerInput(layoutMode) {
          detectTapGestures { offset ->
            val nx = offset.x / size.width.toFloat().coerceAtLeast(1f)
            val ny = offset.y / size.height.toFloat().coerceAtLeast(1f)
            val hit = TOP_HOTSPOTS
              .map { h -> h to hypot((nx - h.nx).toDouble(), (ny - h.ny).toDouble()).toFloat() }
              .filter { (h, d) -> d <= h.radius * 1.4f }
              .minByOrNull { it.second }
              ?.first
            if (hit != null) onTapControl(hit.controlId)
          }
        },
    ) {
      val w = size.width
      val h = size.height

      // Top shell body
      drawRoundRect(
        color = Color(0xFF232136),
        topLeft = Offset(w * 0.06f, h * 0.16f),
        size = Size(w * 0.88f, h * 0.68f),
        cornerRadius = CornerRadius(32f, 32f),
      )
      drawRoundRect(
        color = pal.ink,
        topLeft = Offset(w * 0.06f, h * 0.16f),
        size = Size(w * 0.88f, h * 0.68f),
        cornerRadius = CornerRadius(32f, 32f),
        style = Stroke(width = 4.5f),
      )

      // Left Trigger (ZL / LT)
      val ltSel = selectedControlId == "lt"
      drawRoundRect(
        color = if (ltSel) pal.accent4 else pal.accent2,
        topLeft = Offset(w * 0.11f, h * 0.22f),
        size = Size(w * 0.22f, h * 0.24f),
        cornerRadius = CornerRadius(14f, 14f),
      )
      drawRoundRect(
        color = pal.ink,
        topLeft = Offset(w * 0.11f, h * 0.22f),
        size = Size(w * 0.22f, h * 0.24f),
        cornerRadius = CornerRadius(14f, 14f),
        style = Stroke(width = if (ltSel) 4.5f else 3f),
      )

      // Left Bumper (L / LB)
      val lbSel = selectedControlId == "lb"
      drawRoundRect(
        color = if (lbSel) pal.accent4 else pal.accent1,
        topLeft = Offset(w * 0.10f, h * 0.54f),
        size = Size(w * 0.24f, h * 0.22f),
        cornerRadius = CornerRadius(12f, 12f),
      )
      drawRoundRect(
        color = pal.ink,
        topLeft = Offset(w * 0.10f, h * 0.54f),
        size = Size(w * 0.24f, h * 0.22f),
        cornerRadius = CornerRadius(12f, 12f),
        style = Stroke(width = if (lbSel) 4.5f else 3f),
      )

      // Right Trigger (ZR / RT)
      val rtSel = selectedControlId == "rt"
      drawRoundRect(
        color = if (rtSel) pal.accent4 else pal.accent2,
        topLeft = Offset(w * 0.67f, h * 0.22f),
        size = Size(w * 0.22f, h * 0.24f),
        cornerRadius = CornerRadius(14f, 14f),
      )
      drawRoundRect(
        color = pal.ink,
        topLeft = Offset(w * 0.67f, h * 0.22f),
        size = Size(w * 0.22f, h * 0.24f),
        cornerRadius = CornerRadius(14f, 14f),
        style = Stroke(width = if (rtSel) 4.5f else 3f),
      )

      // Right Bumper (R / RB)
      val rbSel = selectedControlId == "rb"
      drawRoundRect(
        color = if (rbSel) pal.accent4 else pal.accent1,
        topLeft = Offset(w * 0.66f, h * 0.54f),
        size = Size(w * 0.24f, h * 0.22f),
        cornerRadius = CornerRadius(12f, 12f),
      )
      drawRoundRect(
        color = pal.ink,
        topLeft = Offset(w * 0.66f, h * 0.54f),
        size = Size(w * 0.24f, h * 0.22f),
        cornerRadius = CornerRadius(12f, 12f),
        style = Stroke(width = if (rbSel) 4.5f else 3f),
      )

      // Small Sync / Pairing button next to USB-C
      val syncSel = selectedControlId == "sync"
      val syncCenter = Offset(w * 0.415f, h * 0.50f)
      if (syncSel) {
        drawCircle(color = pal.accent4, radius = h * 0.12f, center = syncCenter)
      }
      drawCircle(color = pal.mint, radius = h * 0.075f, center = syncCenter)
      drawCircle(color = pal.ink, radius = h * 0.075f, center = syncCenter, style = Stroke(3f))

      // USB-C Port centered
      drawRoundRect(
        color = Color(0xFFB5B2C8),
        topLeft = Offset(w * 0.47f, h * 0.41f),
        size = Size(w * 0.11f, h * 0.18f),
        cornerRadius = CornerRadius(12f, 12f),
      )
      drawRoundRect(
        color = Color(0xFF12101C),
        topLeft = Offset(w * 0.485f, h * 0.455f),
        size = Size(w * 0.08f, h * 0.09f),
        cornerRadius = CornerRadius(8f, 8f),
      )
    }

    // Crisp text badges for Oberseite controls
    Row(
      modifier = Modifier
        .align(Alignment.TopCenter)
        .fillMaxWidth()
        .padding(horizontal = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      CtrlBadge(pal = pal, text = "$ltLabel (Schnabel + Wheee)", bg = pal.surface)
      CtrlBadge(pal = pal, text = "$rtLabel (Schnabel + Quak)", bg = pal.surface)
    }

    Row(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .padding(horizontal = 8.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      CtrlBadge(pal = pal, text = "$lbLabel (Ja / Kick L)", bg = pal.surface)
      CtrlBadge(pal = pal, text = "● Sync  |  USB-C", bg = pal.mint)
      CtrlBadge(pal = pal, text = "$rbLabel (Nein / Kick R)", bg = pal.surface)
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControllerConfigAndProfilesTab(
  pal: CtrlPalette,
  layoutMode: ControllerLayoutMode,
  bindingsByKey: Map<String, PadButtonBinding>,
  availableSkills: List<String>,
  profiles: List<ControllerProfile>,
  liveDuckConnected: Boolean,
  bindingPickerButton: String?,
  newProfileName: String,
  onSelectLayoutMode: (ControllerLayoutMode) -> Unit,
  onToggleBindingPicker: (String) -> Unit,
  onBindButton: (button: String, skill: String) -> Unit,
  onResetButton: (button: String) -> Unit,
  onResetAllButtons: () -> Unit,
  onRefreshBindings: () -> Unit,
  onApplyProfile: (ControllerProfile) -> Unit,
  onNewProfileNameChange: (String) -> Unit,
  onCreateProfile: () -> Unit,
  onDeleteProfile: (profileId: String) -> Unit,
) {
  var resetAllArmed by remember { mutableStateOf(false) }

  // 1. Konfigurierbare 6 Tasten (a, b, x, y, lb, rb)
  CtrlCard(pal = pal) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "TASTENBELEGUNG (6 FREIE TASTEN)",
        color = pal.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
        modifier = Modifier.weight(1f),
      )
      CtrlPillChip(
        pal = pal,
        text = if (layoutMode == ControllerLayoutMode.NINTENDO_PRO) "Nintendo" else "Xbox",
        selected = true,
        selectedBg = pal.accent3,
        selectedFg = pal.ink,
        onClick = {
          onSelectLayoutMode(
            if (layoutMode == ControllerLayoutMode.NINTENDO_PRO) ControllerLayoutMode.XBOX
            else ControllerLayoutMode.NINTENDO_PRO
          )
        },
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      CtrlActionButton(
        pal = pal,
        text = "↻ Live lesen",
        bg = pal.accent1,
        fg = pal.ink,
        onClick = onRefreshBindings,
        modifier = Modifier.weight(1f),
      )
      CtrlActionButton(
        pal = pal,
        text = if (resetAllArmed) "⚠ Nochmal tippen: Reset" else "↺ Alle zurücksetzen",
        bg = if (resetAllArmed) pal.stop else pal.accent4,
        fg = if (resetAllArmed) Color.White else pal.ink,
        onClick = {
          if (resetAllArmed) {
            resetAllArmed = false
            onResetAllButtons()
          } else {
            resetAllArmed = true
          }
        },
        modifier = Modifier.weight(1f),
        tag = "ctrl_reset_all_btn",
      )
    }

    if (!liveDuckConnected) {
      Text(
        text = "Offline-Ansicht: Verbinde dich mit deiner Microduck, um Änderungen direkt über pad.bind zu speichern.",
        color = pal.subInk,
        fontSize = 11.sp,
      )
    }

    val configurableOrder = listOf("a", "b", "x", "y", "lb", "rb")
    configurableOrder.forEach { btnKey ->
      val ctrlInfo = ControllerSpecCatalog.controlByLogicalKey(btnKey)
      val current = bindingsByKey[btnKey]
      val assignedSkill = current?.skill ?: ControllerSpecCatalog.defaultBindings[btnKey].orEmpty()
      val isOverridden = current?.overridden ?: false
      val isMissing = current?.missingSkill ?: false
      val isExpanded = bindingPickerButton == btnKey

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("ctrl_bind_row_$btnKey")
          .background(pal.bg, RoundedCornerShape(9.dp))
          .border(2.dp, if (isMissing) pal.stop else pal.ink, RoundedCornerShape(9.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "${ctrlInfo?.labelFor(layoutMode) ?: btnKey}  (padd: $btnKey)",
              color = pal.ink,
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
            )
            Text(
              text = "Belegung: ${assignedSkill.ifBlank { "Leer (unbelegt)" }}",
              color = if (isMissing) pal.stop else pal.subInk,
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (isOverridden) {
              CtrlBadge(pal = pal, text = "Geändert", bg = pal.accent3)
            }
            if (isMissing) {
              CtrlBadge(pal = pal, text = "⚠ Skill fehlt", bg = pal.stop, fg = Color.White)
            }
          }
        }

        if (current?.errorDe != null) {
          Text(
            text = "⚠ ${current.errorDe}",
            color = pal.stop,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          CtrlPillChip(
            pal = pal,
            text = if (isExpanded) "▲ Auswahl schließen" else "⚙ Skill wählen",
            selected = isExpanded,
            selectedBg = pal.accent1,
            selectedFg = pal.ink,
            onClick = { onToggleBindingPicker(btnKey) },
            tag = "ctrl_bind_pick_$btnKey",
          )
          CtrlPillChip(
            pal = pal,
            text = "Leeren",
            selected = false,
            onClick = { onBindButton(btnKey, "") },
            tag = "ctrl_bind_clear_$btnKey",
          )
          CtrlPillChip(
            pal = pal,
            text = "↺ Reset",
            selected = false,
            onClick = { onResetButton(btnKey) },
            tag = "ctrl_bind_reset_$btnKey",
          )
        }

        if (isExpanded) {
          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
          ) {
            availableSkills.forEach { skillName ->
              CtrlPillChip(
                pal = pal,
                text = skillName,
                selected = assignedSkill == skillName,
                selectedBg = pal.mint,
                selectedFg = pal.ink,
                onClick = { onBindButton(btnKey, skillName) },
                tag = "ctrl_bind_${btnKey}_$skillName",
              )
            }
          }
        }
      }
    }
  }

  // 2. Geschützte Sicherheitstasten
  CtrlCard(pal = pal, bgColor = pal.bg) {
    Text(
      text = "🔒 GESCHÜTZTE SICHERHEITSTASTEN",
      color = pal.ink,
      fontSize = 12.sp,
      fontWeight = FontWeight.Black,
    )
    Text(
      text = "Diese Tasten sind direkt in der Firmware geschützt und können zum Schutz vor Fehlbedienung nicht überschrieben werden:",
      color = pal.subInk,
      fontSize = 11.sp,
    )
    val protectedItems = listOf(
      "Start (+)" to "Motoren an / Policy / Home-Pose (1,5 s)",
      "Select (−)" to "Ruhe & Servo-Reset (2 s) / Ausschalten (4 s)",
      "Home" to "Gesichtslicht umschalten / Controller wecken",
      "ZL / ZR" to "Schnabel öffnen + Wheee / Quaken",
      "D-Pad" to "4 feste Bewegungsmodi (Gehen / Kopf / Kombi / Haltung)",
    )
    protectedItems.forEach { (btnName, desc) ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "$btnName — $desc",
          color = pal.ink,
          fontSize = 11.sp,
          modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        CtrlBadge(pal = pal, text = "🔒 Geschützt", bg = pal.accent4)
      }
    }
  }

  // 3. Controller-Profile
  CtrlCard(pal = pal) {
    Text(
      text = "CONTROLLER-PROFILE",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )
    Text(
      text = "Wechsle per 1-Tap zwischen vordefinierten oder eigenen Profilen (inkl. automatischem Rollback bei Fehler).",
      color = pal.subInk,
      fontSize = 11.sp,
    )

    profiles.forEach { profile ->
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("ctrl_profile_${profile.id}")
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
          Text(
            text = profile.name,
            color = pal.ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.weight(1f),
          )
          CtrlBadge(
            pal = pal,
            text = if (profile.isBuiltIn) "Vorlage" else "Eigenes Profil",
            bg = if (profile.isBuiltIn) pal.accent3 else pal.mint,
          )
        }
        val summary = listOf("a", "b", "x", "y", "lb", "rb").joinToString(" · ") { k ->
          "$k=${profile.bindings[k].orEmpty().ifBlank { "–" }}"
        }
        Text(
          text = summary,
          color = pal.subInk,
          fontSize = 10.sp,
          fontFamily = FontFamily.Monospace,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          CtrlActionButton(
            pal = pal,
            text = "✓ Anwenden",
            bg = pal.mint,
            fg = pal.ink,
            onClick = { onApplyProfile(profile) },
            tag = "ctrl_profile_apply_${profile.id}",
          )
          if (!profile.isBuiltIn) {
            CtrlActionButton(
              pal = pal,
              text = "🗑 Löschen",
              bg = pal.stop,
              fg = Color.White,
              onClick = { onDeleteProfile(profile.id) },
              tag = "ctrl_profile_delete_${profile.id}",
            )
          }
        }
      }
    }

    // Neues Profil aus aktueller Belegung erstellen
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(pal.bg, RoundedCornerShape(9.dp))
        .border(1.5.dp, pal.ink, RoundedCornerShape(9.dp))
        .padding(9.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Text(
        text = "Neues Profil aus aktueller Belegung speichern:",
        color = pal.ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        OutlinedTextField(
          value = newProfileName,
          onValueChange = onNewProfileNameChange,
          placeholder = { Text("z. B. Wohnzimmer-Tricks", fontSize = 12.sp) },
          singleLine = true,
          textStyle = TextStyle(color = pal.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = pal.ink,
            unfocusedBorderColor = pal.subInk,
            focusedContainerColor = pal.surface,
            unfocusedContainerColor = pal.surface,
          ),
          modifier = Modifier
            .weight(1f)
            .testTag("ctrl_profile_new_input"),
        )
        CtrlActionButton(
          pal = pal,
          text = "+ Neu erstellen",
          bg = pal.primary,
          fg = pal.primaryFg,
          enabled = newProfileName.trim().isNotEmpty(),
          onClick = onCreateProfile,
          tag = "ctrl_profile_create_btn",
        )
      }
    }
  }
}

@Composable
private fun ControllerGuidesTab(
  pal: CtrlPalette,
  query: String,
  expandedIds: Set<String>,
  onQueryChange: (String) -> Unit,
  onToggleGuide: (String) -> Unit,
) {
  val guides = remember(query) { ControllerSpecCatalog.searchGuides(query) }

  CtrlCard(pal = pal) {
    Text(
      text = "WIE FUNKTIONIERT DAS? (14 OFFLINE-ANLEITUNGEN)",
      color = pal.ink,
      fontSize = 13.sp,
      fontWeight = FontWeight.Black,
    )
    OutlinedTextField(
      value = query,
      onValueChange = onQueryChange,
      placeholder = { Text("Suchen (z. B. Greifen, Aufstehen, Überlast, Ausschalten …)", fontSize = 12.sp) },
      singleLine = true,
      textStyle = TextStyle(color = pal.ink, fontSize = 12.sp),
      colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = pal.ink,
        unfocusedBorderColor = pal.subInk,
        focusedContainerColor = pal.bg,
        unfocusedContainerColor = pal.bg,
      ),
      modifier = Modifier
        .fillMaxWidth()
        .testTag("ctrl_guides_search"),
    )

    if (guides.isEmpty()) {
      Text(
        text = "Keine Anleitung zu „$query“ gefunden.",
        color = pal.subInk,
        fontSize = 12.sp,
      )
    } else {
      guides.forEach { guide ->
        val expanded = guide.id in expandedIds
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("ctrl_guide_${guide.id}")
            .background(if (expanded) pal.bg else pal.surface, RoundedCornerShape(9.dp))
            .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
            .clickable { onToggleGuide(guide.id) }
            .padding(10.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = guide.titleDe,
              color = pal.ink,
              fontSize = 12.sp,
              fontWeight = FontWeight.ExtraBold,
              modifier = Modifier.weight(1f),
            )
            Text(
              text = if (expanded) "▲" else "▼",
              color = pal.ink,
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
            )
          }
          if (expanded) {
            guide.stepsDe.forEachIndexed { idx, step ->
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
              ) {
                Box(
                  modifier = Modifier
                    .background(pal.accent1, RoundedCornerShape(5.dp))
                    .border(1.dp, pal.ink, RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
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
                  fontSize = 11.sp,
                  lineHeight = 15.sp,
                  modifier = Modifier.weight(1f),
                )
              }
            }
          }
        }
      }
    }
  }
}
