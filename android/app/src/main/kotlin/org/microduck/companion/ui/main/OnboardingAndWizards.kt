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

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import org.microduck.companion.core.BridgeInstallStep
import org.microduck.companion.core.DiscoveredDuck
import org.microduck.companion.core.I18n
import org.microduck.companion.core.KeystoreCredentialStore
import org.microduck.companion.core.ParsedSetupCode
import org.microduck.companion.core.PollenSetupCodeParser
import org.microduck.companion.core.SshAudioBridgeInstaller
import org.microduck.companion.core.SshHostFingerprint
import org.microduck.companion.core.SupportedLanguage
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private data class WizardPalette(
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

private fun wizardPaletteFor(uiTheme: String): WizardPalette =
  if (uiTheme.equals("sketchbook", ignoreCase = true)) {
    WizardPalette(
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
    WizardPalette(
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
private fun OverlayScrimShell(
  pal: WizardPalette,
  rootTag: String,
  onBackdropClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  Box(
    modifier = modifier
      .fillMaxSize()
      .testTag(rootTag),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.62f))
        .clickable(enabled = onBackdropClick != null) { onBackdropClick?.invoke() },
    )
    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .statusBarsPadding()
        .navigationBarsPadding()
        .imePadding()
        .padding(horizontal = 16.dp, vertical = 14.dp)
        .fillMaxWidth()
        .widthIn(max = 460.dp)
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
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      content = content,
    )
  }
}

@Composable
private fun WizardCard(
  pal: WizardPalette,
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
private fun WizardButton(
  text: String,
  pal: WizardPalette,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  bg: Color = pal.surface,
  fg: Color = pal.ink,
  enabled: Boolean = true,
  fillWidth: Boolean = false,
  padV: Dp = 11.dp,
  padH: Dp = 12.dp,
  fontSizeSp: Int = 12,
) {
  val shape = RoundedCornerShape(pal.radius)
  val effectiveBg = if (enabled) bg else Color(0xFFDAD5CB)
  val effectiveFg = if (enabled) fg else Color(0xFF6B6675)
  Box(
    modifier = (if (fillWidth) modifier.fillMaxWidth() else modifier)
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
      .clip(shape)
      .background(effectiveBg, shape)
      .border(2.5.dp, pal.ink, shape)
      .clickable(enabled = enabled, onClick = onClick)
      .padding(horizontal = padH, vertical = padV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text.uppercase(),
      color = effectiveFg,
      fontWeight = FontWeight.ExtraBold,
      fontSize = fontSizeSp.sp,
      letterSpacing = 0.4.sp,
      textAlign = TextAlign.Center,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun WizardTextField(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  pal: WizardPalette,
  modifier: Modifier = Modifier,
  isPassword: Boolean = false,
) {
  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    label = { Text(label, color = pal.subInk, fontWeight = FontWeight.SemiBold, fontSize = 12.sp) },
    textStyle = TextStyle(color = pal.ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    singleLine = true,
    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
    colors = OutlinedTextFieldDefaults.colors(
      focusedContainerColor = Color.White,
      unfocusedContainerColor = Color.White,
      focusedBorderColor = pal.ink,
      unfocusedBorderColor = pal.ink,
      focusedTextColor = pal.ink,
      unfocusedTextColor = pal.ink,
      cursorColor = pal.ink,
    ),
    shape = RoundedCornerShape(pal.radius),
    modifier = modifier,
  )
}

// ══════════════════════════════════════════════════════════════════════════════
// 1. 5-STEP INTERACTIVE ONBOARDING TUTORIAL OVERLAY
// ══════════════════════════════════════════════════════════════════════════════

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingTutorialOverlay(
  uiTheme: String = "memphis",
  i18n: I18n? = null,
  language: SupportedLanguage = SupportedLanguage.DE,
  onSelectLanguage: (SupportedLanguage) -> Unit = {},
  discoveredDucks: List<DiscoveredDuck> = emptyList(),
  isScanningLan: Boolean = false,
  hasSetupCode: Boolean = false,
  setupCodeRobotId: String = "",
  robotIp: String = "",
  audioBridgeReachable: Boolean = false,
  selectedModelLabel: String = "",
  installedLocalModelsCount: Int = 0,
  onScanLan: () -> Unit = {},
  onSelectDuck: (DiscoveredDuck) -> Unit = {},
  onOpenQrScanner: () -> Unit = {},
  onOpenModelSetup: () -> Unit = {},
  onOpenLocalModelDownloader: () -> Unit = onOpenModelSetup,
  onOpenCloudModelSetup: () -> Unit = onOpenModelSetup,
  onOpenAudioWizard: () -> Unit = {},
  onFinish: () -> Unit,
  onSkip: () -> Unit = onFinish,
  initialStep: Int = 0,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { wizardPaletteFor(uiTheme) }
  var step by remember(initialStep) { mutableIntStateOf(initialStep.coerceIn(0, 5)) }

  fun tr(key: String, fallback: String): String =
    i18n?.tFor(language, key)?.takeIf { it != key } ?: fallback

  val stepTitles = listOf(
    "0/5 ${tr("onboarding.step0_title", "Sprache wählen")}",
    "1/5 ${tr("onboarding.step1_title", "Willkommen bei Microduck")}",
    "2/5 ${tr("onboarding.step5_title", "Sicherheit & 3 Modi")}",
    "3/5 ${tr("onboarding.step2_title", "Ente finden & QR scannen")}",
    "4/5 ${tr("onboarding.step4_title", "KI-Gehirn wählen (Lokal/Cloud + Vision)")}",
    "5/5 ${tr("onboarding.step3_title", "Enten-Audio & Erstes Hallo!")}",
  )

  OverlayScrimShell(
    pal = pal,
    rootTag = "onboarding_overlay",
    onBackdropClick = null,
    modifier = modifier,
  ) {
    // Header + Skip button
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = "MICRODUCK · ${language.nativeName.uppercase()}",
          fontSize = 11.sp,
          fontWeight = FontWeight.Black,
          color = pal.subInk,
          letterSpacing = 0.8.sp,
        )
        Text(
          text = stepTitles[step],
          fontSize = 17.sp,
          fontWeight = FontWeight.Black,
          color = pal.ink,
        )
      }
      WizardButton(
        text = tr("onboarding.btn_skip", "Überspringen"),
        pal = pal,
        onClick = onSkip,
        bg = pal.surface,
        fg = pal.ink,
        padV = 7.dp,
        padH = 10.dp,
        fontSizeSp = 11,
        modifier = Modifier.testTag("onboarding_skip_btn"),
      )
    }

    // Crisp 6-segment progress bar (Step 0 Language .. Step 5 Audio & Finish)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      for (i in 0..5) {
        val barColor = when {
          i < step -> pal.mint
          i == step -> pal.primary
          else -> pal.surface
        }
        Box(
          modifier = Modifier
            .weight(1f)
            .height(10.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(barColor)
            .border(2.dp, pal.ink, RoundedCornerShape(4.dp)),
        )
      }
    }

    // Step body
    when (step) {
      0 -> {
        WizardCard(pal, bgColor = pal.heroBg) {
          Text(
            text = "🌍 Sprache wählen · Choose Language · Choisir · Elegir · 选择语言",
            fontSize = 14.sp,
            fontWeight = FontWeight.Black,
            color = pal.heroFg,
          )
          Text(
            text = tr("onboarding.step0_subtitle", "Du kannst die Sprache jederzeit in den Einstellungen ändern."),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = pal.heroFg,
          )
        }
        WizardCard(pal) {
          Text(
            text = tr("onboarding.step0_hint", "Gilt für Menüs, Spracherkennung, Sprachausgabe und Offline-Hilfe."),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
          Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SupportedLanguage.entries.forEach { lang ->
              val isSelected = lang == language
              WizardButton(
                text = "${lang.flag}  ${lang.nativeName}${if (isSelected) "  ✓" else ""}",
                pal = pal,
                onClick = { onSelectLanguage(lang) },
                bg = if (isSelected) pal.mint else pal.surface,
                fg = pal.ink,
                fillWidth = true,
                padV = 12.dp,
                fontSizeSp = 13,
                modifier = Modifier.testTag("onboarding_lang_${lang.code}"),
              )
            }
          }
        }
      }

      1 -> {
        WizardCard(pal, bgColor = pal.heroBg) {
          Text(
            text = "🦆 ${tr("onboarding.step1_title", "Willkommen bei Microduck")}",
            fontSize = 15.sp,
            fontWeight = FontWeight.Black,
            color = pal.heroFg,
          )
          Text(
            text = tr(
              "onboarding.step1_body",
              "Microduck startet immer lokal und datensparsam: Keine Cloud ohne deine Zustimmung, direkte verschlüsselte LAN-Verbindung (Noise NNpsk0) und alle Erinnerungen bleiben auf deinem Gerät.",
            ),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = pal.heroFg,
          )
        }
        WizardCard(pal) {
          Text("WAS DICH ERWARTET", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.ink)
          Text(
            "• 3 klare Sicherheitsmodi statt komplizierter Menüs\n• Automatische WLAN-Suche & Offline-QR-Scanner\n• Wahlfreies KI-Gehirn: 100 % lokal oder Cloud nach Wahl\n• Optionales Enten-Mikrofon & -Lautsprecher per 1-Klick-Assistent",
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
        }
      }

      2 -> {
        WizardCard(pal, bgColor = pal.accent4) {
          Text("🛡 IMMER SICHER: DIE 3 MODI", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          Text(
            "1. 🔒 ${tr("duck_home.mode_rest", "RUHE")}: ${tr("duck_home.mode_rest_desc", "Ente spricht & sieht – alle Motoren bleiben komplett aus.")}\n" +
              "2. 👀 ${tr("duck_home.mode_head", "KOPF")}: ${tr("duck_home.mode_head_desc", "Schaut dich an, nickt & quakt sicher im Sitzen.")}\n" +
              "3. 🐾 ${tr("duck_home.mode_walk", "LAUFEN")}: ${tr("duck_home.mode_walk_desc", "Erst nach deiner ausdrücklichen Boden-Bestätigung – für freien Boden & Spiele.")}",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = pal.ink,
          )
        }
        WizardCard(pal, bgColor = pal.surface) {
          Text("🛑 ${tr("nav.stop", "NOT-STOPP")}", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.stop)
          Text(
            tr(
              "onboarding.step5_body",
              "Der rote STOPP-Knopf ist immer sichtbar und hält Bewegung, Spielmodus und Sprache sofort an. Dein physisches Gamepad hat stets Vorrang.",
            ),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
        }
      }

      3 -> {
        WizardCard(pal) {
          Text("📡 ${tr("onboarding.step2_title", "Ente finden & koppeln")}", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          Text(
            tr("onboarding.step2_body", "Suche deine Ente automatisch im lokalen WLAN (mDNS + LAN-Scan, ohne Standortberechtigung)."),
            fontSize = 12.sp,
            color = pal.subInk,
          )
          WizardButton(
            text = if (isScanningLan) "⏳ ${tr("common.loading", "Suche läuft …")}" else "🔍 Ente im WLAN suchen",
            pal = pal,
            onClick = onScanLan,
            bg = pal.accent1,
            fg = pal.ink,
            enabled = !isScanningLan,
            fillWidth = true,
            modifier = Modifier.testTag("onboarding_scan_lan"),
          )
          if (discoveredDucks.isNotEmpty()) {
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              discoveredDucks.forEach { duck ->
                val isSelected = duck.ip == robotIp
                WizardButton(
                  text = "🦆 ${duck.name} · ${duck.ip}",
                  pal = pal,
                  onClick = { onSelectDuck(duck) },
                  bg = if (isSelected) pal.mint else pal.surface,
                  fg = pal.ink,
                  padV = 7.dp,
                  padH = 10.dp,
                  fontSizeSp = 11,
                )
              }
            }
          } else if (robotIp.isNotBlank()) {
            Text(
              "Aktuelle WLAN-IP: $robotIp",
              fontSize = 12.sp,
              fontWeight = FontWeight.Bold,
              color = pal.ink,
            )
          }
        }

        WizardCard(pal) {
          Text("📷 SETUP-QR-CODE SCANNEN", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          Text(
            if (hasSetupCode) {
              "✓ Setup-Code gespeichert${if (setupCodeRobotId.isNotBlank()) " ($setupCodeRobotId)" else ""}."
            } else {
              "Scanne den „md1:...“-QR-Code von der Enten-Karte 100 % offline mit der Kamera."
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
          WizardButton(
            text = if (hasSetupCode) "📷 QR-Code neu scannen" else "📷 Setup-QR scannen",
            pal = pal,
            onClick = onOpenQrScanner,
            bg = if (hasSetupCode) pal.mint else pal.primary,
            fg = if (hasSetupCode) pal.ink else pal.primaryFg,
            fillWidth = true,
            modifier = Modifier.testTag("onboarding_qr_btn"),
          )
        }
      }

      4 -> {
        WizardCard(pal, bgColor = pal.heroBg) {
          Text(
            text = "🧠 ${tr("onboarding.step4_title", "KI-Gehirn wählen")}",
            fontWeight = FontWeight.Black,
            fontSize = 15.sp,
            color = pal.heroFg,
          )
          Text(
            text = "Wähle selbst, wie deine Ente denkt – komplett offline auf dem Handy oder optional per Cloud-API.",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = pal.heroFg,
          )
          if (selectedModelLabel.isNotBlank()) {
            Text(
              "Aktiv: $selectedModelLabel",
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = pal.primary,
            )
          }
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          // Option 1: 100% Local on Phone (Privacy-first default)
          WizardCard(pal, bgColor = pal.surface, modifier = Modifier.weight(1f)) {
            Text(
              text = "📱 LOKAL AUF DEM HANDY",
              fontWeight = FontWeight.Black,
              fontSize = 12.sp,
              color = pal.ink,
            )
            Text(
              text = "100 % privat & offline. Lade Gemma 4 direkt in der App – kein PC, kein Cloud-Konto.",
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              color = pal.subInk,
            )
            if (installedLocalModelsCount > 0) {
              Text(
                text = "✓ $installedLocalModelsCount Modell(e) bereit",
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                color = Color(0xFF0E7A56),
              )
            }
            WizardButton(
              text = "⬇ Lokales Modell laden (Gemma 4)",
              pal = pal,
              onClick = onOpenLocalModelDownloader,
              bg = pal.mint,
              fg = pal.ink,
              fillWidth = true,
              padV = 9.dp,
              padH = 8.dp,
              fontSizeSp = 11,
              modifier = Modifier.testTag("onboarding_download_local_model"),
            )
          }

          // Option 2: Optional Cloud AI (Gemini / OpenAI / Anthropic / LAN)
          WizardCard(pal, bgColor = pal.surface, modifier = Modifier.weight(1f)) {
            Text(
              text = "☁ CLOUD-KI (OPTIONAL)",
              fontWeight = FontWeight.Black,
              fontSize = 12.sp,
              color = pal.ink,
            )
            Text(
              text = "Z. B. Gemini Live, OpenAI, Anthropic oder Ollama im LAN – nur mit deinem eigenen API-Schlüssel.",
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              color = pal.subInk,
            )
            WizardButton(
              text = "☁ Cloud-KI einrichten",
              pal = pal,
              onClick = onOpenCloudModelSetup,
              bg = pal.accent3,
              fg = pal.ink,
              fillWidth = true,
              padV = 9.dp,
              padH = 8.dp,
              fontSizeSp = 11,
              modifier = Modifier.testTag("onboarding_setup_cloud_model"),
            )
          }
        }
      }

      else -> {
        WizardCard(pal) {
          Text("🎙 ${tr("onboarding.step3_title", "Enten-Audio-Brücke (Optional)")}", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          Text(
            if (audioBridgeReachable) {
              "✓ Enten-Audio-Brücke (Port 9446) ist bereits erreichbar! Mikrofon & Lautsprecher der Ente können direkt genutzt werden."
            } else {
              tr(
                "onboarding.step3_body",
                "Standardmäßig nutzt die App Handy-Audio oder WebRTC. Mit dem 1-Klick-Assistenten aktivierst du optional die reine Audio-Brücke im flüchtigen RAM (/run) der Ente – rückstandsfrei entfernbar!",
              )
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
          WizardButton(
            text = if (audioBridgeReachable) "🎙 Audio-Assistent öffnen (Aktiv)" else "🎙 Enten-Audio-Assistent starten",
            pal = pal,
            onClick = onOpenAudioWizard,
            bg = if (audioBridgeReachable) pal.mint else pal.accent1,
            fg = pal.ink,
            fillWidth = true,
            modifier = Modifier.testTag("onboarding_audio_wizard_btn"),
          )
        }
        WizardCard(pal, bgColor = pal.accent4) {
          Text("🎉 ERSTES HALLO!", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          Text(
            tr("onboarding.step5_body", "Tippe gleich auf „Sprechen“ und sag einfach „Hallo Ente“ oder probiere einen kurzen Trick im Ruhe- oder Kopf-Modus aus."),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = pal.ink,
          )
        }
      }
    }

    // Bottom navigation buttons
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (step > 0) {
        WizardButton(
          text = "← ${tr("onboarding.btn_back", "Zurück")}",
          pal = pal,
          onClick = { step = (step - 1).coerceAtLeast(0) },
          bg = pal.surface,
          fg = pal.ink,
          modifier = Modifier
            .weight(1f)
            .testTag("onboarding_back_btn"),
          fillWidth = true,
        )
      }
      if (step < 5) {
        WizardButton(
          text = "${tr("onboarding.btn_next", "Weiter")} →",
          pal = pal,
          onClick = { step = (step + 1).coerceAtMost(5) },
          bg = pal.primary,
          fg = pal.primaryFg,
          modifier = Modifier
            .weight(1f)
            .testTag("onboarding_next_btn"),
          fillWidth = true,
        )
      } else {
        WizardButton(
          text = "✓ ${tr("onboarding.btn_finish", "Los geht's!")}",
          pal = pal,
          onClick = onFinish,
          bg = pal.mint,
          fg = pal.ink,
          modifier = Modifier
            .weight(1f)
            .testTag("onboarding_finish_btn"),
          fillWidth = true,
        )
      }
    }
  }
}

// ══════════════════════════════════════════════════════════════════════════════
// 2. 100% OFFLINE CAMERA-X + ML KIT QR SETUP-CODE SCANNER OVERLAY
// ══════════════════════════════════════════════════════════════════════════════

@Composable
fun QrSetupScannerOverlay(
  uiTheme: String = "memphis",
  onCodeScanned: (ParsedSetupCode) -> Unit,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { wizardPaletteFor(uiTheme) }
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED,
    )
  }
  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    hasCameraPermission = granted
  }

  var torchEnabled by remember { mutableStateOf(false) }
  var hasFlashUnit by remember { mutableStateOf(false) }
  var boundCamera by remember { mutableStateOf<Camera?>(null) }
  var statusHint by remember {
    mutableStateOf("Halte den Microduck-QR-Code („md1:...“) ruhig in den Rahmen. Läuft 100 % offline.")
  }
  val codeEmitted = remember { AtomicBoolean(false) }

  // Camera permission is requested explicitly when the user taps "Kamera freigeben"
  // (never auto-hijacks focus on overlay open, so users can also paste codes or close immediately).

  OverlayScrimShell(
    pal = pal,
    rootTag = "qr_scanner_overlay",
    onBackdropClick = onDismiss,
    modifier = modifier,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        text = "📷 SETUP-QR SCANNEN",
        fontWeight = FontWeight.Black,
        fontSize = 16.sp,
        color = pal.ink,
      )
      WizardButton(
        text = "✕ Schließen",
        pal = pal,
        onClick = onDismiss,
        bg = pal.surface,
        fg = pal.ink,
        padV = 7.dp,
        padH = 10.dp,
        fontSizeSp = 11,
        modifier = Modifier.testTag("qr_scanner_close_btn"),
      )
    }

    if (hasCameraPermission) {
      val previewShape = RoundedCornerShape(pal.radius)
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .aspectRatio(1.15f)
          .clip(previewShape)
          .background(Color.Black, previewShape)
          .border(3.dp, pal.ink, previewShape),
        contentAlignment = Alignment.Center,
      ) {
        CameraXQrPreview(
          lifecycleOwner = lifecycleOwner,
          onCameraBound = { cam ->
            boundCamera = cam
            hasFlashUnit = cam?.cameraInfo?.hasFlashUnit() == true
          },
          onQrRawDetected = { raw ->
            val parsed = PollenSetupCodeParser.parse(raw)
            if (parsed != null) {
              if (codeEmitted.compareAndSet(false, true)) {
                onCodeScanned(parsed)
              }
            } else {
              statusHint = "QR erkannt, aber kein gültiger Microduck-Setup-Code („md1:...“)."
            }
          },
          onCameraError = { errDe ->
            statusHint = errDe
          },
        )
        // Crisp viewfinder frame overlay
        Box(
          modifier = Modifier
            .fillMaxWidth(0.68f)
            .aspectRatio(1f)
            .border(3.dp, pal.primary, RoundedCornerShape(14.dp)),
        )
      }
    } else {
      WizardCard(pal, bgColor = pal.accent4) {
        Text("KAMERA-BERECHTIGUNG BENÖTIGT", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.ink)
        Text(
          "Ohne Kamera kannst du den Setup-Code auch direkt aus der Zwischenablage einfügen.",
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          color = pal.ink,
        )
        WizardButton(
          text = "Kamera freigeben",
          pal = pal,
          onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
          bg = pal.primary,
          fg = pal.primaryFg,
          fillWidth = true,
        )
      }
    }

    Text(
      text = statusHint,
      fontSize = 12.sp,
      fontWeight = FontWeight.Bold,
      color = pal.subInk,
    )

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (hasCameraPermission && hasFlashUnit) {
        WizardButton(
          text = if (torchEnabled) "🔦 Licht: AN" else "🔦 Licht: AUS",
          pal = pal,
          onClick = {
            val next = !torchEnabled
            torchEnabled = next
            runCatching { boundCamera?.cameraControl?.enableTorch(next) }
          },
          bg = if (torchEnabled) pal.accent4 else pal.surface,
          fg = pal.ink,
          modifier = Modifier.weight(1f),
          fillWidth = true,
        )
      }
      WizardButton(
        text = "📋 Aus Zwischenablage",
        pal = pal,
        onClick = {
          val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
          val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
          val parsed = PollenSetupCodeParser.parse(clipText)
          if (parsed != null) {
            if (codeEmitted.compareAndSet(false, true)) {
              onCodeScanned(parsed)
            }
          } else {
            statusHint = if (clipText.isBlank()) {
              "Die Zwischenablage ist leer. Kopiere zuerst deinen „md1:...“-Setup-Code."
            } else {
              "Text in der Zwischenablage ist kein gültiger Microduck-Setup-Code („md1:...“)."
            }
          }
        },
        bg = pal.accent1,
        fg = pal.ink,
        modifier = Modifier
          .weight(1f)
          .testTag("qr_scanner_paste_btn"),
        fillWidth = true,
      )
    }
  }
}

@OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraXQrPreview(
  lifecycleOwner: androidx.lifecycle.LifecycleOwner,
  onCameraBound: (Camera?) -> Unit,
  onQrRawDetected: (String) -> Unit,
  onCameraError: (String) -> Unit,
) {
  val context = LocalContext.current
  val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
  val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
  val barcodeScanner = remember {
    val opts = BarcodeScannerOptions.Builder()
      .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
      .build()
    BarcodeScanning.getClient(opts)
  }
  val previewView = remember {
    PreviewView(context).apply {
      implementationMode = PreviewView.ImplementationMode.COMPATIBLE
      scaleType = PreviewView.ScaleType.FILL_CENTER
    }
  }

  DisposableEffect(lifecycleOwner) {
    val providerFuture = ProcessCameraProvider.getInstance(context)
    var cameraProvider: ProcessCameraProvider? = null

    providerFuture.addListener(
      {
        try {
          val provider = providerFuture.get()
          cameraProvider = provider
          val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
          }
          val imageAnalysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
          imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
            val mediaImage = imageProxy.image
            if (mediaImage == null) {
              imageProxy.close()
              return@setAnalyzer
            }
            val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            barcodeScanner.process(inputImage)
              .addOnSuccessListener(mainExecutor) { barcodes ->
                val raw = barcodes.firstNotNullOfOrNull { it.rawValue?.takeIf { s -> s.isNotBlank() } }
                if (raw != null) {
                  onQrRawDetected(raw)
                }
              }
              .addOnCompleteListener {
                imageProxy.close()
              }
          }

          provider.unbindAll()
          val camera = provider.bindToLifecycle(
            lifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            preview,
            imageAnalysis,
          )
          onCameraBound(camera)
        } catch (e: Exception) {
          onCameraBound(null)
          onCameraError("Kamera konnte nicht gestartet werden: ${e.message ?: "unbekannter Fehler"}")
        }
      },
      mainExecutor,
    )

    onDispose {
      onCameraBound(null)
      runCatching { cameraProvider?.unbindAll() }
      runCatching { barcodeScanner.close() }
      runCatching { analysisExecutor.shutdown() }
    }
  }

  AndroidView(
    factory = { previewView },
    modifier = Modifier.fillMaxSize(),
  )
}

// ══════════════════════════════════════════════════════════════════════════════
// 3. ZERO-TYPING 1-CLICK SSH AUDIO-BRIDGE WIZARD OVERLAY
// ══════════════════════════════════════════════════════════════════════════════

@Composable
fun AudioBridgeWizardOverlay(
  robotIp: String,
  uiTheme: String = "memphis",
  installer: SshAudioBridgeInstaller? = null,
  creds: KeystoreCredentialStore? = null,
  bridgeAlreadyRunning: Boolean = false,
  onBridgeStatusChanged: (Boolean) -> Unit = {},
  onTestDuckSpeaker: (() -> Unit)? = null,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val pal = remember(uiTheme) { wizardPaletteFor(uiTheme) }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val activeInstaller = remember(installer, context) {
    installer ?: SshAudioBridgeInstaller(context)
  }

  // Step 0 = Auto 1-Click Setup (RESET 5s + Auto-Pin + Erweitert), 2 = 6-Step Progress, 3 = Done + Test + 1-Tap Uninstall
  var step by remember(bridgeAlreadyRunning) { mutableIntStateOf(if (bridgeAlreadyRunning) 3 else 0) }
  var ipInput by remember(robotIp) { mutableStateOf(robotIp.trim()) }
  var port22Open by remember { mutableStateOf(false) }
  var fingerprintResult by remember { mutableStateOf<SshHostFingerprint?>(null) }
  var fetchedFpForIp by remember { mutableStateOf("") }
  var fpChangedWarning by remember { mutableStateOf(false) }
  var allowFpUpdate by remember { mutableStateOf(false) }
  var fingerprintLoading by remember { mutableStateOf(false) }
  var advancedExpanded by remember { mutableStateOf(false) }
  var sshUser by remember { mutableStateOf(SshAudioBridgeInstaller.DEFAULT_SSH_USER) }
  var sshPass by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var resultOk by remember { mutableStateOf(bridgeAlreadyRunning) }
  var installPersistent by remember { mutableStateOf<Boolean?>(null) }
  var statusMessage by remember { mutableStateOf("") }
  val progressSteps = remember { mutableStateListOf<BridgeInstallStep>() }

  // Reset cached fingerprint when IP changes
  LaunchedEffect(ipInput) {
    val trimmed = ipInput.trim()
    if (trimmed != fetchedFpForIp) {
      fingerprintResult = null
      fpChangedWarning = false
      allowFpUpdate = false
    }
  }

  // Live Port-22 poller on Step 0
  LaunchedEffect(step, ipInput) {
    if (step != 0) return@LaunchedEffect
    while (isActive) {
      val trimmed = ipInput.trim()
      port22Open = if (trimmed.isNotEmpty()) {
        activeInstaller.isPort22Open(trimmed, timeoutMs = 800)
      } else {
        false
      }
      delay(1_500L)
    }
  }

  // Automatic background host-key fetch & auto-pin once Port 22 opens (once per IP)
  LaunchedEffect(step, port22Open, ipInput) {
    if (step != 0 || !port22Open) return@LaunchedEffect
    val trimmed = ipInput.trim()
    if (trimmed.isEmpty() || fetchedFpForIp == trimmed) return@LaunchedEffect
    fingerprintLoading = true
    val fp = activeInstaller.fetchHostFingerprint(trimmed)
    fingerprintResult = fp
    fingerprintLoading = false
    if (fp.ok) {
      fetchedFpForIp = trimmed
      val pinned = creds?.loadPinnedSshHostKey(trimmed)
      if (pinned == null) {
        creds?.savePinnedSshHostKey(trimmed, fp.sha256Fingerprint)
        fpChangedWarning = false
        allowFpUpdate = false
      } else if (pinned == fp.sha256Fingerprint) {
        fpChangedWarning = false
        allowFpUpdate = false
      } else {
        fpChangedWarning = true
        allowFpUpdate = false
      }
    }
  }

  fun launchAutoInstall() {
    val trimmedIp = ipInput.trim()
    if (trimmedIp.isEmpty()) {
      statusMessage = "Bitte gib zuerst die WLAN-IP deiner Ente ein."
      return
    }
    val fp = fingerprintResult?.takeIf { it.ok }?.sha256Fingerprint.orEmpty()
    val passChars = sshPass.toCharArray()
    sshPass = "" // Clear ephemeral Compose string immediately; installer zeroes CharArray in finally
    progressSteps.clear()
    statusMessage = ""
    busy = true
    step = 2

    scope.launch {
      val res = activeInstaller.installBridgeAuto(
        ip = trimmedIp,
        creds = creds,
        customUsername = sshUser.trim().ifBlank { SshAudioBridgeInstaller.DEFAULT_SSH_USER },
        customPasswordChars = passChars,
        expectedFingerprint = fp,
        allowFingerprintUpdate = allowFpUpdate,
        onProgress = { s ->
          val idx = progressSteps.indexOfFirst { it.stepIndex == s.stepIndex }
          if (idx >= 0) progressSteps[idx] = s else progressSteps.add(s)
        },
      )
      busy = false
      resultOk = res.ok
      statusMessage = res.messageDe
      if (res.ok) {
        installPersistent = res.persistent
        fpChangedWarning = false
        allowFpUpdate = false
        onBridgeStatusChanged(true)
        step = 3
        onTestDuckSpeaker?.invoke()
      } else if (res.needsCustomPassword) {
        advancedExpanded = true
        step = 0
      }
    }
  }

  fun launchAutoUninstall() {
    val trimmedIp = ipInput.trim()
    if (trimmedIp.isEmpty()) {
      statusMessage = "Keine IP-Adresse der Ente bekannt."
      return
    }
    val passChars = sshPass.toCharArray()
    sshPass = ""
    busy = true
    statusMessage = "Entferne Audio-Brücke …"

    scope.launch {
      val res = activeInstaller.uninstallBridgeAuto(
        ip = trimmedIp,
        creds = creds,
        customUsername = sshUser.trim().ifBlank { SshAudioBridgeInstaller.DEFAULT_SSH_USER },
        customPasswordChars = passChars,
        expectedFingerprint = fingerprintResult?.takeIf { it.ok }?.sha256Fingerprint.orEmpty(),
        allowFingerprintUpdate = allowFpUpdate,
      )
      busy = false
      statusMessage = res.messageDe
      if (res.ok) {
        resultOk = false
        installPersistent = null
        onBridgeStatusChanged(false)
        step = 0
      } else if (res.needsCustomPassword) {
        advancedExpanded = true
        step = 0
      }
    }
  }

  val stepBadge = when (step) {
    0 -> "1-KLICK EINRICHTUNG · AUTOMATISCH"
    2 -> "EINRICHTUNG LÄUFT · 6 SCHRITTE"
    else -> "FERTIG · ENTEN-AUDIO AKTIV"
  }

  OverlayScrimShell(
    pal = pal,
    rootTag = "audio_wizard_overlay",
    onBackdropClick = if (!busy) onDismiss else null,
    modifier = modifier,
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
          text = stepBadge,
          fontSize = 11.sp,
          fontWeight = FontWeight.Black,
          color = pal.subInk,
          letterSpacing = 0.7.sp,
        )
        Text(
          text = "🎙 ENTEN-AUDIO-ASSISTENT",
          fontSize = 16.sp,
          fontWeight = FontWeight.Black,
          color = pal.ink,
        )
      }
      WizardButton(
        text = "✕",
        pal = pal,
        onClick = onDismiss,
        enabled = !busy,
        bg = pal.surface,
        fg = pal.ink,
        padV = 7.dp,
        padH = 11.dp,
        fontSizeSp = 12,
        modifier = Modifier.testTag("wizard_close_btn"),
      )
    }

    when (step) {
      // ── STEP 0: 1-TAP ZERO-TYPING AUTO SETUP ───────────────────────────
      0 -> {
        WizardCard(pal) {
          Text("1-KLICK ENTEN-TON (OHNE EINTIPPEN)", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.ink)
          Text(
            "1. Halte die RESET-Öffnung an der Ente 5 Sekunden gedrückt (bis es kurz hupt & blau blinkt). Die App erkennt die Verbindung und den SSH-Schlüssel automatisch.",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.subInk,
          )
          WizardTextField(
            value = ipInput,
            onValueChange = { ipInput = it },
            label = "WLAN-IP der Ente (z. B. 192.168.1.42)",
            pal = pal,
            modifier = Modifier.fillMaxWidth(),
          )

          val fpOk = fingerprintResult?.ok == true
          val pillBg = when {
            fpChangedWarning -> pal.accent4
            port22Open && fpOk -> pal.mint
            port22Open -> pal.accent1
            else -> pal.accent4
          }
          val pillText = when {
            fpChangedWarning -> "⚠ SSH-SCHLÜSSEL DER ENTE HAT SICH GEÄNDERT"
            port22Open && fpOk -> "✓ RESET erkannt & SSH-Schlüssel automatisch hinterlegt – kein Eintippen nötig!"
            port22Open && fingerprintLoading -> "⏳ RESET erkannt – prüfe SSH-Schlüssel automatisch …"
            port22Open -> "● PORT 22 OFFEN – BEREIT FÜR 1-KLICK"
            else -> "○ PORT 22 ZU – WARTE AUF RESET (5 SEK.)"
          }
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("wizard_port22_pill")
              .clip(RoundedCornerShape(pal.radius))
              .background(pillBg)
              .border(2.5.dp, pal.ink, RoundedCornerShape(pal.radius))
              .padding(horizontal = 12.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
          ) {
            Text(
              text = pillText,
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
              color = pal.ink,
              textAlign = TextAlign.Center,
            )
          }

          if (fpChangedWarning) {
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFFFF4D6), RoundedCornerShape(8.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                .padding(10.dp),
            ) {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                  "Der SSH-Schlüssel der Ente weicht vom gespeicherten Schlüssel ab (z. B. nach Firmware-Update oder Neu-Flashen).",
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Bold,
                  color = pal.ink,
                )
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  modifier = Modifier.clickable { allowFpUpdate = !allowFpUpdate },
                ) {
                  Checkbox(
                    checked = allowFpUpdate,
                    onCheckedChange = { allowFpUpdate = it },
                    colors = CheckboxDefaults.colors(
                      checkedColor = pal.ink,
                      uncheckedColor = pal.ink,
                      checkmarkColor = Color.White,
                    ),
                  )
                  Text(
                    text = "Neuen Schlüssel übernehmen",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black,
                    color = pal.ink,
                  )
                }
              }
            }
          }
        }

        if (statusMessage.isNotBlank()) {
          WizardCard(pal, bgColor = pal.accent4) {
            Text(statusMessage, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = pal.stop)
          }
        }

        WizardButton(
          text = "🚀 Enten-Ton jetzt automatisch einrichten (1-Klick)",
          pal = pal,
          onClick = { launchAutoInstall() },
          bg = if (port22Open && (!fpChangedWarning || allowFpUpdate)) pal.mint else pal.primary,
          fg = if (port22Open && (!fpChangedWarning || allowFpUpdate)) pal.ink else pal.primaryFg,
          enabled = !busy && ipInput.isNotBlank() && (!fpChangedWarning || allowFpUpdate),
          fillWidth = true,
          padV = 13.dp,
          fontSizeSp = 13,
          modifier = Modifier.testTag("wizard_deploy_btn"),
        )

        // Collapsible Advanced section (collapsed by default!)
        WizardCard(pal, bgColor = pal.surface) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clickable { advancedExpanded = !advancedExpanded }
              .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "⚙ Erweitert (nur bei geändertem SSH-Passwort)",
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
              color = pal.subInk,
              modifier = Modifier.weight(1f),
            )
            Text(
              text = if (advancedExpanded) "▲" else "▼",
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
              color = pal.ink,
            )
          }

          if (advancedExpanded) {
            Text(
              "Standardmäßig meldet sich die App automatisch als „microduck“ an und hinterlegt einen eigenen Ed25519-Schlüssel im Keystore. Passwörter werden nie gespeichert.",
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              color = pal.subInk,
            )
            WizardTextField(
              value = sshUser,
              onValueChange = { sshUser = it },
              label = "SSH-Benutzername (Standard: microduck)",
              pal = pal,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("wizard_ssh_user"),
            )
            WizardTextField(
              value = sshPass,
              onValueChange = { sshPass = it },
              label = "Eigenes SSH-Passwort (optional, flüchtig)",
              pal = pal,
              isPassword = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("wizard_ssh_pass"),
            )
            val fp = fingerprintResult
            if (fp != null && fp.ok) {
              Text(
                text = "SHA-256 Fingerabdruck (${fp.algorithm}):",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = pal.subInk,
              )
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                  .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
                  .padding(8.dp),
              ) {
                Text(
                  text = fp.sha256Fingerprint,
                  fontSize = 11.sp,
                  fontFamily = FontFamily.Monospace,
                  fontWeight = FontWeight.Bold,
                  color = pal.ink,
                )
              }
            }
          }
        }
      }

      // ── STEP 2: LIVE 6-STEP PROGRESS CHECKLIST ─────────────────────────
      2 -> {
        WizardCard(pal) {
          Text("⚙ EINRICHTUNG LÄUFT (6 SCHRITTE)", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.ink)
          val defaultLabels = listOf(
            "1/6 Audio-Brücke & SHA-256 prüfen",
            "2/6 SSH-Schlüssel & automatische Anmeldung",
            "3/6 SFTP-Upload nach /tmp",
            "4/6 Krypto-Selbsttest (--self-test)",
            "5/6 Systemdienst dauerhaft/flüchtig starten",
            "6/6 Port 9446 verifizieren",
          )
          for (i in 1..SshAudioBridgeInstaller.TOTAL_INSTALL_STEPS) {
            val recorded = progressSteps.firstOrNull { it.stepIndex == i }
            val icon = when {
              recorded == null -> "○"
              !recorded.ok -> "✕"
              busy && i == progressSteps.maxOfOrNull { it.stepIndex } -> "⏳"
              else -> "✓"
            }
            val label = recorded?.labelDe ?: defaultLabels[i - 1]
            val color = when {
              recorded == null -> pal.subInk
              !recorded.ok -> pal.stop
              else -> pal.ink
            }
            Text(
              text = "$icon $label",
              fontSize = 12.sp,
              fontWeight = if (recorded != null) FontWeight.Bold else FontWeight.Medium,
              color = color,
            )
          }
        }

        if (statusMessage.isNotBlank()) {
          WizardCard(pal, bgColor = if (resultOk) pal.mint else pal.accent4) {
            Text(statusMessage, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = pal.ink)
          }
        }

        if (!busy && !resultOk) {
          WizardButton(
            text = "← Zurück & erneut versuchen",
            pal = pal,
            onClick = { step = 0 },
            bg = pal.primary,
            fg = pal.primaryFg,
            fillWidth = true,
          )
        }
      }

      // ── STEP 3 (STEP D): DONE + SPEAKER TEST + 1-TAP UNINSTALL ─────────
      else -> {
        WizardCard(pal, bgColor = pal.mint) {
          Text("✓ ENTEN-AUDIO-BRÜCKE AKTIV!", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
          val persistBadge = when (installPersistent) {
            true -> "💾 Dauerhaft (über Neustarts aktiv)"
            false -> "⚡ Flüchtig im RAM (nach Neustart 1-Klick-Wiederherstellung)"
            null -> "🎙 Port 9446 erreichbar (Noise NNpsk0)"
          }
          Text(
            text = persistBadge,
            fontSize = 12.sp,
            fontWeight = FontWeight.Black,
            color = pal.ink,
          )
          Text(
            statusMessage.ifBlank {
              "Die verschlüsselte Audio-Brücke (Noise NNpsk0, Port 9446) läuft auf deiner Ente."
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = pal.ink,
          )
          if (onTestDuckSpeaker != null) {
            WizardButton(
              text = "🔊 Test-Ton auf Ente abspielen",
              pal = pal,
              onClick = { onTestDuckSpeaker.invoke() },
              enabled = !busy,
              bg = pal.primary,
              fg = pal.primaryFg,
              fillWidth = true,
              modifier = Modifier.testTag("wizard_test_speaker_btn"),
            )
          }
        }

        WizardCard(pal) {
          Text("🗑 RÜCKSTANDSFREI ENTFERNEN (1-KLICK)", fontWeight = FontWeight.Black, fontSize = 13.sp, color = pal.ink)
          Text(
            "Stoppt und entfernt Dienst & Binärdatei (dauerhaft und /run) automatisch per hinterlegtem SSH-Zugang und prüft, dass Port 9446 wieder geschlossen ist.",
            fontSize = 12.sp,
            color = pal.subInk,
          )
          WizardButton(
            text = if (busy) "⏳ Entferne …" else "🗑 Entfernen",
            pal = pal,
            onClick = { launchAutoUninstall() },
            enabled = !busy,
            bg = pal.stop,
            fg = Color.White,
            fillWidth = true,
            modifier = Modifier.testTag("wizard_uninstall_btn"),
          )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          WizardButton(
            text = "← Zurück",
            pal = pal,
            onClick = { step = 0 },
            enabled = !busy,
            bg = pal.surface,
            fg = pal.ink,
            modifier = Modifier
              .weight(0.8f)
              .testTag("wizard_stepd_back_btn"),
            fillWidth = true,
          )
          WizardButton(
            text = "FERTIG & SCHLIESSEN",
            pal = pal,
            onClick = onDismiss,
            enabled = !busy,
            bg = pal.ink,
            fg = Color.White,
            modifier = Modifier.weight(1.4f),
            fillWidth = true,
          )
        }
      }
    }
  }
}
