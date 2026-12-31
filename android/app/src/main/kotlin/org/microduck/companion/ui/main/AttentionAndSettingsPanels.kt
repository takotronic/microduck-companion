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

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import org.microduck.companion.core.AttentionMode
import org.microduck.companion.core.CapabilityStatus
import org.microduck.companion.core.FaceGazeConfig
import org.microduck.companion.core.RobotCapabilitiesSnapshot
import org.microduck.companion.core.RobotSettingEntry
import org.microduck.companion.core.RobotSettingsCatalog
import org.microduck.companion.core.SavedDuckProfile
import org.microduck.companion.core.SettingSaveState
import org.microduck.companion.core.SettingTransport
import org.microduck.companion.core.SettingValueType
import org.microduck.companion.core.TrackingOverlayState
import java.util.Locale
import kotlin.math.roundToInt

private data class AttnPalette(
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

private fun attnPaletteFor(uiTheme: String): AttnPalette =
  if (uiTheme.equals("sketchbook", ignoreCase = true)) {
    AttnPalette(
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
    AttnPalette(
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
private fun AttnCard(
  pal: AttnPalette,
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
private fun AttnButton(
  pal: AttnPalette,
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
private fun AttnChip(
  pal: AttnPalette,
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
private fun AttnBadge(
  pal: AttnPalette,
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

// =================================================================================================
// 1. Attention & Tracking Panel
// =================================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AttentionTrackingPanel(
  uiTheme: String,
  activeMode: AttentionMode,
  overlayState: TrackingOverlayState,
  gazeConfig: FaceGazeConfig,
  liveDuckConnected: Boolean,
  hasPersonDetector: Boolean,
  onSelectMode: (AttentionMode, walkConfirmed: Boolean) -> Unit,
  onUpdateGazeConfig: (FaceGazeConfig) -> Unit,
  onResetGazeNeutral: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { attnPaletteFor(uiTheme) }
  var walkConfirmed by remember { mutableStateOf(false) }
  var showFollowSafetyPrompt by remember { mutableStateOf(false) }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    // Header & klare Trennung lokal vs. nativ
    AttnCard(pal = pal, bgColor = pal.heroBg) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "AUFMERKSAMKEIT & BLICKKONTAKT",
            color = pal.heroFg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Black,
          )
          Text(
            text = "Präzise Gesichts-Kopfverfolgung (lokal, ohne biometrische Profile) vs. natives Firmware-[follow].",
            color = pal.heroFg.copy(alpha = 0.88f),
            fontSize = 11.sp,
          )
        }
        Spacer(Modifier.width(8.dp))
        AttnBadge(
          pal = pal,
          text = if (liveDuckConnected) "● LIVE" else "ℹ OFFLINE",
          bg = if (liveDuckConnected) pal.mint else pal.accent4,
        )
      }
    }

    // Live-Statuszeile
    AttnCard(pal = pal) {
      val statusPillText = when {
        overlayState.preemptedByManual -> "MANUELL UNTERBROCHEN"
        activeMode == AttentionMode.OFF -> "AUS"
        overlayState.targetLocked -> "ZIEL GESPERRT"
        overlayState.isSearching -> "SUCHE AKTIV"
        else -> "ZIEL VERLOREN"
      }
      val statusPillBg = when {
        overlayState.preemptedByManual -> pal.accent2
        activeMode == AttentionMode.OFF -> pal.bg
        overlayState.targetLocked -> pal.mint
        overlayState.isSearching -> pal.accent4
        else -> pal.accent3
      }
      val statusPillFg = if (overlayState.preemptedByManual) Color.White else pal.ink

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        AttnBadge(pal = pal, text = statusPillText, bg = statusPillBg, fg = statusPillFg)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
          overlayState.distanceM?.let { dist ->
            AttnBadge(
              pal = pal,
              text = String.format(Locale.GERMAN, "Distanz: %.2f m", dist),
              bg = pal.accent1,
            )
          }
          if (overlayState.personCount > 0) {
            AttnBadge(pal = pal, text = "👤 ${overlayState.personCount}", bg = pal.bg)
          }
          if (overlayState.duckCount > 0) {
            AttnBadge(pal = pal, text = "🦆 ${overlayState.duckCount}", bg = pal.bg)
          }
        }
      }

      Text(
        text = overlayState.statusDe,
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
      )

      if (overlayState.clipped) {
        Text(
          text = "ℹ Ziel befindet sich am Bildrand (clipped) – Kopfposition begrenzt.",
          color = pal.subInk,
          fontSize = 10.sp,
        )
      }
    }

    // 6 Modus-Buttons
    AttnCard(pal = pal) {
      Text(
        text = "MODUS WÄHLEN",
        color = pal.ink,
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
      )

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        AttentionMode.entries.forEach { mode ->
          val isSelected = activeMode == mode
          val bg = when {
            isSelected && mode == AttentionMode.FOLLOW_ME -> pal.stop
            isSelected && mode == AttentionMode.LOOK_AT_ME -> pal.mint
            isSelected -> pal.accent1
            else -> pal.surface
          }
          val fg = if (isSelected && mode == AttentionMode.FOLLOW_ME) Color.White else pal.ink
          AttnChip(
            pal = pal,
            text = when (mode) {
              AttentionMode.OFF -> "⏹ Aus"
              AttentionMode.LOOK_AT_ME -> "👁 Schau mich an"
              AttentionMode.WATCH_PEOPLE -> "👤 Personen beobachten"
              AttentionMode.WATCH_DUCKS -> "🦆 Enten beobachten"
              AttentionMode.WATCH_ALL -> "👀 Alle beobachten"
              AttentionMode.FOLLOW_ME -> "🚶 Folge mir"
            },
            selected = isSelected,
            selectedBg = bg,
            selectedFg = fg,
            onClick = {
              if (mode == AttentionMode.FOLLOW_ME) {
                showFollowSafetyPrompt = true
                if (walkConfirmed) {
                  onSelectMode(AttentionMode.FOLLOW_ME, true)
                }
              } else {
                showFollowSafetyPrompt = false
                onSelectMode(mode, false)
              }
            },
            tag = "attn_mode_${mode.name}",
          )
        }
      }

      Text(
        text = activeMode.descriptionDe,
        color = pal.subInk,
        fontSize = 11.sp,
      )

      // Explizite Trennung: Lokal vs. Natives Firmware-[follow]
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.bg, RoundedCornerShape(8.dp))
          .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(
          text = "Datenschutz & Funktions-Trennung:",
          color = pal.ink,
          fontSize = 11.sp,
          fontWeight = FontWeight.ExtraBold,
        )
        Text(
          text = "• „Schau mich an“: Präzise Gesichts-Kopfverfolgung (lokal, ohne biometrische Profile). Reine Kopfbewegung — löst niemals selbstständiges Laufen aus.",
          color = pal.subInk,
          fontSize = 10.sp,
          lineHeight = 14.sp,
        )
        Text(
          text = "• „Beobachten“ & „Folge mir“: Natives Firmware-[follow] auf der Microduck (${if (hasPersonDetector) "Personen-Detektor bereit" else "Personen-Detektor fehlt auf der Ente"}).",
          color = pal.subInk,
          fontSize = 10.sp,
          lineHeight = 14.sp,
        )
      }

      // Explizite Sicherheitsfreigabe für FOLLOW_ME (niemals durch reine Kopfverfolgung aktiviert!)
      if (showFollowSafetyPrompt || activeMode == AttentionMode.FOLLOW_ME) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(pal.accent4.copy(alpha = 0.28f), RoundedCornerShape(9.dp))
            .border(2.dp, pal.stop, RoundedCornerShape(9.dp))
            .padding(10.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = "⚠ SICHERHEITSFREIGABE FÜR „FOLGE MIR“",
            color = pal.stop,
            fontSize = 11.sp,
            fontWeight = FontWeight.Black,
          )
          Text(
            text = "Selbstständiges Laufen wird niemals durch reine Kopfverfolgung aktiviert. Bitte prüfe zuerst die Umgebung (keine Treppen, Tischkanten oder Kabel).",
            color = pal.ink,
            fontSize = 11.sp,
          )
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable { walkConfirmed = !walkConfirmed },
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Checkbox(
              checked = walkConfirmed,
              onCheckedChange = { walkConfirmed = it },
              colors = CheckboxDefaults.colors(
                checkedColor = pal.stop,
                uncheckedColor = pal.ink,
              ),
              modifier = Modifier.testTag("attn_follow_walk_confirm"),
            )
            Text(
              text = "Boden ist frei – aktives Hinterherlaufen freigeben.",
              color = pal.ink,
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              modifier = Modifier.weight(1f),
            )
          }
          AttnButton(
            pal = pal,
            text = if (activeMode == AttentionMode.FOLLOW_ME) "✓ Folge mir ist aktiv" else "🚶 Folge mir jetzt aktivieren",
            bg = pal.stop,
            fg = Color.White,
            enabled = walkConfirmed,
            onClick = { onSelectMode(AttentionMode.FOLLOW_ME, true) },
            modifier = Modifier.fillMaxWidth(),
            tag = "attn_follow_activate_btn",
          )
        }
      }
    }

    // Feineinstellung für sanfte Gesichts-Kopfverfolgung
    AttnCard(pal = pal) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "BLICK-FEINEINSTELLUNG",
          color = pal.ink,
          fontSize = 13.sp,
          fontWeight = FontWeight.Black,
        )
        AttnButton(
          pal = pal,
          text = "◎ Neutral ausrichten",
          bg = pal.accent3,
          fg = pal.ink,
          onClick = onResetGazeNeutral,
          tag = "attn_reset_neutral_btn",
        )
      }

      GazeParamSlider(
        pal = pal,
        label = "Glättung (Weichheit)",
        valueText = String.format(Locale.GERMAN, "%.2f", gazeConfig.smoothingAlpha),
        value = gazeConfig.smoothingAlpha,
        range = 0.10f..0.85f,
        onValueChange = { onUpdateGazeConfig(gazeConfig.copy(smoothingAlpha = it)) },
      )

      GazeParamSlider(
        pal = pal,
        label = "Totzone gegen Zittern",
        valueText = "${(gazeConfig.deadzone * 100f).roundToInt()} %",
        value = (gazeConfig.deadzone * 100f).coerceIn(2f, 18f),
        range = 2f..18f,
        onValueChange = { pct ->
          onUpdateGazeConfig(gazeConfig.copy(deadzone = (pct / 100f).coerceIn(0.02f, 0.18f)))
        },
      )

      GazeParamSlider(
        pal = pal,
        label = "Max. Kopfgeschwindigkeit",
        valueText = String.format(Locale.GERMAN, "%.2f rad/s", gazeConfig.maxAngularVelRadS),
        value = gazeConfig.maxAngularVelRadS.coerceIn(0.20f, 1.40f),
        range = 0.20f..1.40f,
        onValueChange = { onUpdateGazeConfig(gazeConfig.copy(maxAngularVelRadS = it)) },
      )

      GazeParamSlider(
        pal = pal,
        label = "Zeit bis Sichtverlust",
        valueText = "${gazeConfig.lossTimeoutMs} ms",
        value = gazeConfig.lossTimeoutMs.toFloat().coerceIn(600f, 5000f),
        range = 600f..5000f,
        onValueChange = { ms ->
          val snapped = ((ms / 100f).roundToInt() * 100L).coerceIn(600L, 5000L)
          onUpdateGazeConfig(gazeConfig.copy(lossTimeoutMs = snapped))
        },
      )
    }
  }
}

@Composable
private fun GazeParamSlider(
  pal: AttnPalette,
  label: String,
  valueText: String,
  value: Float,
  range: ClosedFloatingPointRange<Float>,
  onValueChange: (Float) -> Unit,
) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(text = label, color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
      Text(
        text = valueText,
        color = pal.subInk,
        fontSize = 11.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFamily = FontFamily.Monospace,
      )
    }
    Slider(
      value = value.coerceIn(range.start, range.endInclusive),
      onValueChange = onValueChange,
      valueRange = range,
      colors = SliderDefaults.colors(
        thumbColor = pal.ink,
        activeTrackColor = pal.accent1,
        inactiveTrackColor = pal.bg,
      ),
    )
  }
}

// =================================================================================================
// 2. Tracking Camera Overlay HUD
// =================================================================================================

@Composable
fun TrackingCameraOverlayHud(
  overlayState: TrackingOverlayState,
  modifier: Modifier = Modifier,
) {
  val statusLabel = when {
    overlayState.preemptedByManual -> "MANUELL"
    overlayState.mode == AttentionMode.OFF -> "AUS"
    overlayState.targetLocked -> "VERFOLGT"
    overlayState.isSearching -> "SUCHE"
    else -> "VERLOREN"
  }
  val statusColor = when {
    overlayState.preemptedByManual -> Color(0xFFE62E83)
    overlayState.mode == AttentionMode.OFF -> Color(0xFF5A566B)
    overlayState.targetLocked -> Color(0xFF3BE8A8)
    overlayState.isSearching -> Color(0xFFFFE14D)
    else -> Color(0xFFC4B0FF)
  }
  val statusTextColor = if (overlayState.preemptedByManual || overlayState.mode == AttentionMode.OFF) {
    Color.White
  } else {
    Color(0xFF111116)
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .testTag("tracking_camera_overlay_hud"),
  ) {
    // Face bounding boxes & lock frame
    Canvas(modifier = Modifier.fillMaxSize()) {
      val w = size.width
      val h = size.height
      overlayState.faceBoxes.forEachIndexed { idx, box ->
        val boxW = (box.widthRatio.coerceIn(0.08f, 0.9f) * w)
        val boxH = (boxW * 1.15f).coerceAtMost(h * 0.9f)
        val left = (box.centerX * w - boxW / 2f).coerceIn(4f, (w - boxW - 4f).coerceAtLeast(4f))
        val top = (box.centerY * h - boxH / 2f).coerceIn(4f, (h - boxH - 4f).coerceAtLeast(4f))
        val isPrimary = idx == 0 && overlayState.targetLocked
        val frameColor = if (isPrimary) Color(0xFF3BE8A8) else Color(0xFFFFE14D)

        // Subtle full outline
        drawRoundRect(
          color = frameColor.copy(alpha = 0.65f),
          topLeft = Offset(left, top),
          size = Size(boxW, boxH),
          cornerRadius = CornerRadius(10f, 10f),
          style = Stroke(width = if (isPrimary) 3.5f else 2f),
        )

        // Crisp corner brackets for primary lock
        if (isPrimary) {
          val corner = (boxW * 0.22f).coerceIn(12f, 28f)
          val strokeW = 5.5f
          // Top-left
          drawLine(frameColor, Offset(left, top), Offset(left + corner, top), strokeW, StrokeCap.Round)
          drawLine(frameColor, Offset(left, top), Offset(left, top + corner), strokeW, StrokeCap.Round)
          // Top-right
          drawLine(frameColor, Offset(left + boxW, top), Offset(left + boxW - corner, top), strokeW, StrokeCap.Round)
          drawLine(frameColor, Offset(left + boxW, top), Offset(left + boxW, top + corner), strokeW, StrokeCap.Round)
          // Bottom-left
          drawLine(frameColor, Offset(left, top + boxH), Offset(left + corner, top + boxH), strokeW, StrokeCap.Round)
          drawLine(frameColor, Offset(left, top + boxH), Offset(left, top + boxH - corner), strokeW, StrokeCap.Round)
          // Bottom-right
          drawLine(frameColor, Offset(left + boxW, top + boxH), Offset(left + boxW - corner, top + boxH), strokeW, StrokeCap.Round)
          drawLine(frameColor, Offset(left + boxW, top + boxH), Offset(left + boxW, top + boxH - corner), strokeW, StrokeCap.Round)
        }
      }
    }

    // Top HUD status pill + distance
    if (overlayState.mode != AttentionMode.OFF || overlayState.faceBoxes.isNotEmpty()) {
      Row(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier = Modifier
            .background(statusColor, RoundedCornerShape(8.dp))
            .border(1.5.dp, Color(0xFF111116), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
          Text(
            text = "● $statusLabel",
            color = statusTextColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
          )
        }
        overlayState.distanceM?.let { dist ->
          Box(
            modifier = Modifier
              .background(Color(0xCC111116), RoundedCornerShape(8.dp))
              .padding(horizontal = 8.dp, vertical = 4.dp),
          ) {
            Text(
              text = String.format(Locale.GERMAN, "%.2f m", dist),
              color = Color.White,
              fontSize = 10.sp,
              fontWeight = FontWeight.ExtraBold,
            )
          }
        }
      }
    }
  }
}

// =================================================================================================
// 3. Robot Settings Inspector Panel (Multi-Duck, Capabilities, 8 Sections, In-Window Info Sheet)
// =================================================================================================

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RobotSettingsInspectorPanel(
  uiTheme: String,
  capabilities: RobotCapabilitiesSnapshot,
  entries: List<RobotSettingEntry>,
  savedDucks: List<SavedDuckProfile>,
  activeDuckId: String?,
  expertMode: Boolean,
  onToggleExpertMode: () -> Unit,
  onRefreshCapabilities: () -> Unit,
  onApplySetting: (key: String, value: String, safetyConfirmed: Boolean) -> Unit,
  onResetSetting: (key: String) -> Unit,
  onSwitchDuck: (duckId: String) -> Unit,
  onDeleteDuck: (duckId: String) -> Unit,
  buildRobotctlCommand: (key: String, value: String) -> String,
  onOpenInfoEntry: ((RobotSettingEntry) -> Unit)? = null,
  onOpenSafetyConfirm: ((RobotSettingEntry, String) -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { attnPaletteFor(uiTheme) }
  val context = LocalContext.current
  var selectedSectionId by remember { mutableStateOf<String?>(null) }
  var infoSheetEntry by remember { mutableStateOf<RobotSettingEntry?>(null) }
  var pendingSafetyConfirm by remember { mutableStateOf<Pair<RobotSettingEntry, String>?>(null) }
  var copiedFeedbackKey by remember { mutableStateOf<String?>(null) }
  var pendingDeleteDuckId by remember { mutableStateOf<String?>(null) }

  val entriesBySection = remember(entries) { entries.groupBy { it.def.sectionId } }

  Box(modifier = modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // 1. Multi-Duck-Umschalter
      AttnCard(pal = pal, bgColor = pal.heroBg) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "GERÄTE- & ENTEN-EINSTELLUNGEN",
              color = pal.heroFg,
              fontSize = 14.sp,
              fontWeight = FontWeight.Black,
            )
            Text(
              text = "Jede gespeicherte Ente behält eigene Einstellungen, Skills & Controller-Profile.",
              color = pal.heroFg.copy(alpha = 0.85f),
              fontSize = 11.sp,
            )
          }
          Spacer(Modifier.width(8.dp))
          AttnChip(
            pal = pal,
            text = if (expertMode) "🔧 Experte: AN" else "🔧 Experte: AUS",
            selected = expertMode,
            selectedBg = pal.accent4,
            selectedFg = pal.ink,
            onClick = onToggleExpertMode,
            tag = "settings_expert_toggle",
          )
        }

        // Multi-Duck-Switcher Row
        FlowRow(
          modifier = Modifier
            .fillMaxWidth()
            .testTag("duck_switcher_row"),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (savedDucks.isEmpty()) {
            AttnBadge(pal = pal, text = "Noch keine Ente gespeichert", bg = pal.accent4)
          } else {
            savedDucks.forEach { duck ->
              val isActive = duck.id == activeDuckId
              Row(
                modifier = Modifier
                  .clip(RoundedCornerShape(8.dp))
                  .background(if (isActive) pal.mint else pal.surface, RoundedCornerShape(8.dp))
                  .border(if (isActive) 2.5.dp else 1.5.dp, pal.ink, RoundedCornerShape(8.dp))
                  .clickable { onSwitchDuck(duck.id) }
                  .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = "🦆 ${duck.name}${if (duck.ip.isNotBlank()) " (${duck.ip})" else ""}",
                  color = pal.ink,
                  fontSize = 11.sp,
                  fontWeight = if (isActive) FontWeight.Black else FontWeight.SemiBold,
                )
                if (savedDucks.size > 1) {
                  val isArmed = pendingDeleteDuckId == duck.id
                  Text(
                    text = if (isArmed) "Löschen?" else "✕",
                    color = if (isArmed) Color.White else pal.stop,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier
                      .testTag("duck_delete_${duck.id}")
                      .then(
                        if (isArmed) Modifier.background(pal.stop, RoundedCornerShape(5.dp)) else Modifier
                      )
                      .clickable {
                        if (isArmed) {
                          pendingDeleteDuckId = null
                          onDeleteDuck(duck.id)
                        } else {
                          pendingDeleteDuckId = duck.id
                        }
                      }
                      .padding(horizontal = if (isArmed) 5.dp else 2.dp, vertical = 1.dp),
                  )
                }
              }
            }
          }
        }
      }

      // 2. Automatische Fähigkeits-Übersicht
      AttnCard(pal = pal) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = "ERKANNTE FÄHIGKEITEN DER ENTE",
            color = pal.ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.weight(1f),
          )
          AttnButton(
            pal = pal,
            text = "↻ Prüfen",
            bg = pal.accent1,
            fg = pal.ink,
            onClick = onRefreshCapabilities,
            tag = "settings_refresh_caps_btn",
          )
        }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          AttnBadge(
            pal = pal,
            text = when {
              capabilities.isSimulated -> "🧪 Simulation"
              capabilities.connected -> "● Verbunden"
              else -> "○ Getrennt"
            },
            bg = if (capabilities.connected) pal.mint else pal.accent4,
          )
          AttnBadge(pal = pal, text = "Firmware: ${capabilities.firmwareVersion}", bg = pal.bg)
          AttnBadge(pal = pal, text = "model_api: ${capabilities.modelApi}", bg = pal.accent3)
          AttnBadge(
            pal = pal,
            text = "Detektoren: ${if (capabilities.hasPersonDetector) "Person ✓" else "Person ✕"} · ${if (capabilities.hasDuckDetector) "Ente ✓" else "Ente ✕"}",
            bg = pal.bg,
          )
          AttnBadge(
            pal = pal,
            text = "Skills: ${capabilities.builtInSkills.size} eingebaut + ${capabilities.installedSkills.size} extra",
            bg = pal.bg,
          )
          AttnBadge(pal = pal, text = "Pad: ${capabilities.padStatus}", bg = pal.bg)
        }

        capabilities.capabilities.forEach { cap ->
          val statusBg = when (cap.status) {
            CapabilityStatus.AVAILABLE -> pal.mint
            CapabilityStatus.REQUIRES_SSH -> pal.accent3
            CapabilityStatus.MISSING_FIRMWARE, CapabilityStatus.MISSING_MODEL -> pal.accent4
            else -> pal.bg
          }
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .background(pal.bg, RoundedCornerShape(7.dp))
              .border(1.dp, pal.ink, RoundedCornerShape(7.dp))
              .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(text = cap.labelDe, color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
              if (cap.detailDe.isNotBlank()) {
                Text(text = cap.detailDe, color = pal.subInk, fontSize = 10.sp)
              }
            }
            Spacer(Modifier.width(6.dp))
            AttnBadge(pal = pal, text = cap.status.labelDe, bg = statusBg)
          }
        }
      }

      // 3. Bereichs-Filterchips
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
      ) {
        AttnChip(
          pal = pal,
          text = "Alle Bereiche",
          selected = selectedSectionId == null,
          selectedBg = pal.primary,
          selectedFg = pal.primaryFg,
          onClick = { selectedSectionId = null },
          tag = "settings_section_all",
        )
        RobotSettingsCatalog.sections.forEach { sec ->
          AttnChip(
            pal = pal,
            text = "${sectionIconGlyph(sec.icon)} ${sec.titleDe}",
            selected = selectedSectionId == sec.id,
            selectedBg = pal.accent1,
            selectedFg = pal.ink,
            onClick = { selectedSectionId = if (selectedSectionId == sec.id) null else sec.id },
            tag = "settings_section_${sec.id}",
          )
        }
      }

      // 4. Alle gegliederten Einstellungsbereiche
      val visibleSections = RobotSettingsCatalog.sections.filter {
        selectedSectionId == null || it.id == selectedSectionId
      }

      visibleSections.forEach { section ->
        val sectionEntries = entriesBySection[section.id].orEmpty()
        if (sectionEntries.isNotEmpty()) {
          AttnCard(pal = pal) {
            Text(
              text = "${sectionIconGlyph(section.icon)} ${section.titleDe.uppercase(Locale.GERMAN)}",
              color = pal.ink,
              fontSize = 13.sp,
              fontWeight = FontWeight.Black,
            )

            sectionEntries.forEach { entry ->
              SettingEntryCard(
                pal = pal,
                entry = entry,
                expertMode = expertMode,
                copiedFeedback = copiedFeedbackKey == entry.def.key,
                buildRobotctlCommand = buildRobotctlCommand,
                onOpenInfo = {
                  if (onOpenInfoEntry != null) {
                    onOpenInfoEntry(entry)
                  } else {
                    infoSheetEntry = entry
                  }
                },
                onRequestApply = { newVal ->
                  if (entry.def.safetyConfirm && newVal == "true" && entry.value != "true") {
                    if (onOpenSafetyConfirm != null) {
                      onOpenSafetyConfirm(entry, newVal)
                    } else {
                      pendingSafetyConfirm = entry to newVal
                    }
                  } else {
                    onApplySetting(entry.def.key, newVal, false)
                  }
                },
                onReset = { onResetSetting(entry.def.key) },
                onCopyCommand = { cmd ->
                  copyTextToClipboard(context, "robotctl", cmd)
                  copiedFeedbackKey = entry.def.key
                },
              )
            }
          }
        }
      }
    }

    // Local fallback overlays when not hoisted to root Box in MainScreen
    if (onOpenInfoEntry == null) {
      infoSheetEntry?.let { entry ->
        RobotSettingInfoOverlay(
          uiTheme = uiTheme,
          entry = entry,
          buildRobotctlCommand = buildRobotctlCommand,
          onCopied = { copiedFeedbackKey = entry.def.key },
          onDismiss = { infoSheetEntry = null },
        )
      }
    }

    if (onOpenSafetyConfirm == null) {
      pendingSafetyConfirm?.let { (entry, pendingVal) ->
        RobotSettingSafetyConfirmOverlay(
          uiTheme = uiTheme,
          entry = entry,
          onAccept = {
            onApplySetting(entry.def.key, pendingVal, true)
            pendingSafetyConfirm = null
          },
          onDismiss = { pendingSafetyConfirm = null },
        )
      }
    }
  }
}

@Composable
internal fun RobotSettingInfoOverlay(
  uiTheme: String,
  entry: RobotSettingEntry,
  buildRobotctlCommand: (key: String, value: String) -> String,
  onCopied: () -> Unit = {},
  onDismiss: () -> Unit,
) {
  val pal = remember(uiTheme) { attnPaletteFor(uiTheme) }
  val context = LocalContext.current
  val sshCmd = if (entry.def.transport == SettingTransport.ROBOTD_TOML_SSH) {
    runCatching { buildRobotctlCommand(entry.def.key, entry.value) }.getOrNull()
      ?.takeIf { it.isNotBlank() && !it.startsWith("#") }
  } else null
  val displayCmd = sshCmd?.let { formatSudoRobotctl(it) }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .testTag("setting_info_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.62f))
        .clickable(onClick = onDismiss),
    )
    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .padding(horizontal = 14.dp, vertical = 18.dp)
        .fillMaxWidth()
        .widthIn(max = 460.dp)
        .heightIn(max = 560.dp)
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
        Text(
          text = "ℹ ${entry.def.labelDe}",
          color = pal.ink,
          fontSize = 14.sp,
          fontWeight = FontWeight.Black,
          modifier = Modifier.weight(1f),
        )
        AttnChip(
          pal = pal,
          text = "✕",
          selected = false,
          onClick = onDismiss,
          tag = "setting_info_close_btn",
        )
      }

      Text(
        text = entry.descriptionDe,
        color = pal.ink,
        fontSize = 12.sp,
        lineHeight = 17.sp,
      )

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.surface, RoundedCornerShape(8.dp))
          .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
          .padding(9.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Text(text = "Technischer Schlüssel: ${entry.expertKey}", color = pal.subInk, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        Text(text = "Aktueller Wert: ${entry.value} ${entry.unit}".trim(), color = pal.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Text(text = "Standardwert: ${entry.defaultValue} ${entry.unit}".trim(), color = pal.subInk, fontSize = 11.sp)
        if (entry.min != null && entry.max != null) {
          Text(text = "Erlaubter Bereich: ${entry.min} bis ${entry.max} ${entry.unit}".trim(), color = pal.subInk, fontSize = 11.sp)
        }
        Text(
          text = "Speicherort / Übertragung: ${transportLabelDe(entry.def.transport)}",
          color = pal.subInk,
          fontSize = 11.sp,
        )
        entry.def.requiresRestart?.let { svc ->
          Text(
            text = "⚠ Auswirkung: Dienst „$svc“ muss nach der Änderung neu gestartet werden.",
            color = pal.stop,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
          )
        }
        entry.def.requiresDetector?.let { det ->
          Text(
            text = "ℹ Voraussetzung: Detektor „$det“ auf der Ente erforderlich.",
            color = pal.ink,
            fontSize = 11.sp,
          )
        }
        if (entry.def.safetyConfirm) {
          Text(
            text = "🛡 Sicherheitshinweis: Aktivierung erfordert bewusste Bestätigung (freier Boden / Community-Vertrauen).",
            color = pal.stop,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
          )
        }
      }

      if (displayCmd != null) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF1A142D), RoundedCornerShape(8.dp))
            .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
            .padding(9.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = "SSH-Befehl für die Microduck:",
            color = pal.accent1,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
          )
          Text(
            text = displayCmd,
            color = Color.White,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
          )
          AttnButton(
            pal = pal,
            text = "📋 Befehl kopieren",
            bg = pal.mint,
            fg = pal.ink,
            onClick = {
              copyTextToClipboard(context, "robotctl", displayCmd)
              onCopied()
            },
          )
        }
      }

      AttnButton(
        pal = pal,
        text = "Verstanden & Schließen",
        bg = pal.primary,
        fg = pal.primaryFg,
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }
}

@Composable
internal fun RobotSettingSafetyConfirmOverlay(
  uiTheme: String,
  entry: RobotSettingEntry,
  onAccept: () -> Unit,
  onDismiss: () -> Unit,
) {
  val pal = remember(uiTheme) { attnPaletteFor(uiTheme) }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .testTag("setting_safety_confirm_overlay"),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.62f))
        .clickable(onClick = onDismiss),
    )
    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .padding(horizontal = 14.dp, vertical = 20.dp)
        .fillMaxWidth()
        .widthIn(max = 440.dp)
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
        .border(3.dp, pal.stop, shape)
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = "⚠ SICHERHEITSBESTÄTIGUNG",
        color = pal.stop,
        fontSize = 14.sp,
        fontWeight = FontWeight.Black,
      )
      Text(
        text = "Möchtest du „${entry.def.labelDe}“ wirklich aktivieren?",
        color = pal.ink,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
      )
      Text(
        text = entry.descriptionDe,
        color = pal.subInk,
        fontSize = 11.sp,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        AttnButton(
          pal = pal,
          text = "Abbrechen",
          bg = pal.surface,
          fg = pal.ink,
          onClick = onDismiss,
          modifier = Modifier.weight(1f),
        )
        AttnButton(
          pal = pal,
          text = "Ja, aktivieren",
          bg = pal.stop,
          fg = Color.White,
          onClick = onAccept,
          modifier = Modifier.weight(1f),
          tag = "setting_safety_confirm_accept",
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingEntryCard(
  pal: AttnPalette,
  entry: RobotSettingEntry,
  expertMode: Boolean,
  copiedFeedback: Boolean,
  buildRobotctlCommand: (key: String, value: String) -> String,
  onOpenInfo: () -> Unit,
  onRequestApply: (String) -> Unit,
  onReset: () -> Unit,
  onCopyCommand: (String) -> Unit,
) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .testTag("setting_row_${entry.def.key}")
      .background(pal.bg, RoundedCornerShape(9.dp))
      .border(1.8.dp, if (entry.saveState == SettingSaveState.CONFLICT || entry.saveState == SettingSaveState.FAILED) pal.stop else pal.ink, RoundedCornerShape(9.dp))
      .padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp),
  ) {
    // Title row + Info Button + Reset
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = entry.def.labelDe,
          color = pal.ink,
          fontSize = 12.sp,
          fontWeight = FontWeight.Black,
        )
        if (expertMode) {
          Text(
            text = "${entry.expertKey} · ${entry.def.transport.wireName}",
            color = pal.subInk,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
          )
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        AttnChip(
          pal = pal,
          text = "ℹ",
          selected = false,
          onClick = onOpenInfo,
          tag = "setting_info_${entry.def.key}",
        )
        AttnChip(
          pal = pal,
          text = "↺",
          selected = false,
          onClick = onReset,
          tag = "setting_reset_${entry.def.key}",
        )
      }
    }

    // Status badges
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(5.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      when (entry.saveState) {
        SettingSaveState.CONFIRMED -> AttnBadge(pal = pal, text = "✓ Bestätigt", bg = pal.mint)
        SettingSaveState.SAVING -> AttnBadge(pal = pal, text = "⏳ Speichert", bg = pal.accent4)
        SettingSaveState.CONFLICT -> AttnBadge(pal = pal, text = "⚠ Konflikt", bg = pal.stop, fg = Color.White)
        SettingSaveState.FAILED -> AttnBadge(pal = pal, text = "⚠ Fehler", bg = pal.stop, fg = Color.White)
        SettingSaveState.IDLE -> Unit
      }
      if (entry.def.transport == SettingTransport.ROBOTD_TOML_SSH) {
        AttnBadge(pal = pal, text = "SSH nötig", bg = pal.accent3)
      }
      if (entry.def.safetyConfirm) {
        AttnBadge(pal = pal, text = "🛡 Sicherheitsbestätigung", bg = pal.accent4)
      }
    }

    // Value Control
    when (entry.def.type) {
      SettingValueType.BOOLEAN -> {
        val checked = entry.value.equals("true", ignoreCase = true)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = if (checked) "Aktiviert (Standard: ${if (entry.defaultValue == "true") "An" else "Aus"})"
            else "Deaktiviert (Standard: ${if (entry.defaultValue == "true") "An" else "Aus"})",
            color = pal.subInk,
            fontSize = 11.sp,
            modifier = Modifier.weight(1f),
          )
          Switch(
            checked = checked,
            onCheckedChange = { onRequestApply(it.toString()) },
            colors = SwitchDefaults.colors(
              checkedThumbColor = pal.ink,
              checkedTrackColor = pal.mint,
              uncheckedThumbColor = pal.ink,
              uncheckedTrackColor = pal.surface,
            ),
            modifier = Modifier.testTag("setting_switch_${entry.def.key}"),
          )
        }
      }

      SettingValueType.INT, SettingValueType.FLOAT -> {
        val minV = (entry.min ?: 0.0).toFloat()
        val maxV = (entry.max ?: 100.0).toFloat().coerceAtLeast(minV + 0.1f)
        val stepV = (entry.step ?: if (entry.def.type == SettingValueType.INT) 1.0 else 0.05).toFloat()
        val parsed = entry.value.toFloatOrNull()?.coerceIn(minV, maxV) ?: minV
        var sliderVal by remember(entry.def.key, entry.value) { mutableFloatStateOf(parsed) }

        val formattedVal = if (entry.def.type == SettingValueType.INT) {
          "${sliderVal.roundToInt()} ${entry.unit}".trim()
        } else {
          String.format(Locale.US, "%.2f %s", sliderVal, entry.unit).trim()
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Text(
            text = "Wert: $formattedVal",
            color = pal.ink,
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
          )
          Text(
            text = "Bereich: ${formatBound(minV, entry.def.type)}–${formatBound(maxV, entry.def.type)} ${entry.unit} · Standard: ${entry.defaultValue}",
            color = pal.subInk,
            fontSize = 10.sp,
          )
        }

        Slider(
          value = sliderVal,
          onValueChange = { raw ->
            val snapped = if (stepV > 0f) {
              ((raw / stepV).roundToInt() * stepV).coerceIn(minV, maxV)
            } else raw
            sliderVal = snapped
          },
          onValueChangeFinished = {
            val out = if (entry.def.type == SettingValueType.INT) {
              sliderVal.roundToInt().toString()
            } else {
              String.format(Locale.US, "%.2f", sliderVal)
            }
            onRequestApply(out)
          },
          valueRange = minV..maxV,
          colors = SliderDefaults.colors(
            thumbColor = pal.ink,
            activeTrackColor = pal.accent1,
            inactiveTrackColor = pal.surface,
          ),
        )
      }

      SettingValueType.ENUM -> {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(5.dp),
          verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
          entry.options.forEach { opt ->
            AttnChip(
              pal = pal,
              text = opt.labelDe,
              selected = entry.value == opt.value,
              selectedBg = pal.accent1,
              selectedFg = pal.ink,
              onClick = { onRequestApply(opt.value) },
              tag = "setting_opt_${entry.def.key}_${opt.value}",
            )
          }
        }
      }

      SettingValueType.STRING -> {
        var textVal by remember(entry.def.key, entry.value) { mutableStateOf(entry.value) }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          OutlinedTextField(
            value = textVal,
            onValueChange = { textVal = it },
            singleLine = true,
            textStyle = TextStyle(color = pal.ink, fontSize = 12.sp),
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = pal.ink,
              unfocusedBorderColor = pal.subInk,
              focusedContainerColor = pal.surface,
              unfocusedContainerColor = pal.surface,
            ),
            modifier = Modifier.weight(1f),
          )
          AttnButton(
            pal = pal,
            text = "Übernehmen",
            bg = pal.mint,
            fg = pal.ink,
            onClick = { onRequestApply(textVal) },
          )
        }
      }
    }

    // Error / conflict message
    entry.errorMessageDe?.let { msg ->
      Text(
        text = msg,
        color = if (entry.saveState == SettingSaveState.FAILED || entry.saveState == SettingSaveState.CONFLICT) pal.stop else pal.subInk,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
      )
    }

    // Copyable sudo robotctl command for ROBOTD_TOML_SSH settings (never double-prefix "sudo ")
    if (entry.def.transport == SettingTransport.ROBOTD_TOML_SSH) {
      val cmd = remember(entry.def.key, entry.value) {
        runCatching { buildRobotctlCommand(entry.def.key, entry.value) }.getOrNull()
          ?.takeIf { it.isNotBlank() && !it.startsWith("#") }
      }
      if (cmd != null) {
        val displayCmd = formatSudoRobotctl(cmd)
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF1A142D), RoundedCornerShape(7.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = displayCmd,
            color = Color(0xFF38E8F8),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
          )
          Spacer(Modifier.width(6.dp))
          AttnChip(
            pal = pal,
            text = if (copiedFeedback) "✓ Kopiert" else "📋 Kopieren",
            selected = copiedFeedback,
            selectedBg = pal.mint,
            selectedFg = pal.ink,
            onClick = { onCopyCommand(displayCmd) },
          )
        }
      }
    }
  }
}

private fun formatBound(v: Float, type: SettingValueType): String =
  if (type == SettingValueType.INT) v.roundToInt().toString()
  else String.format(Locale.US, "%.2f", v)

private fun sectionIconGlyph(icon: String): String = when (icon) {
  "eye" -> "👁"
  "camera" -> "📷"
  "walk" -> "🦆"
  "face" -> "🙂"
  "volume" -> "🔊"
  "gamepad" -> "🎮"
  "spark" -> "✨"
  "store" -> "🛒"
  else -> "⚙"
}

private fun transportLabelDe(t: SettingTransport): String = when (t) {
  SettingTransport.RPC -> "Direkt live über WLAN-RPC (mit Rücklese-Prüfung)"
  SettingTransport.APP_LOCAL -> "Lokal in der App (pro Ente getrennt)"
  SettingTransport.ROBOTD_TOML_SSH -> "Auf der Microduck über robotctl / SSH (robotd.toml)"
}

private fun formatSudoRobotctl(cmd: String): String {
  val trimmed = cmd.trim()
  return if (trimmed.startsWith("sudo ", ignoreCase = true)) trimmed else "sudo $trimmed"
}

private fun copyTextToClipboard(context: Context, label: String, text: String) {
  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
  cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
