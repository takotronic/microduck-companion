package org.microduck.companion.ui.main

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent as AndroidIntent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import org.microduck.companion.BuildConfig
import org.microduck.companion.core.AttentionMode
import org.microduck.companion.core.ConnectionPhase
import org.microduck.companion.core.ConnectionTestResult
import org.microduck.companion.core.ControllerDpadMode
import org.microduck.companion.core.ControllerProfile
import org.microduck.companion.core.ControllerSpecCatalog
import org.microduck.companion.core.CustomTrickSequence
import org.microduck.companion.core.DiscoveredDuck
import org.microduck.companion.core.DiscoveredModel
import org.microduck.companion.core.EpisodicMemory
import org.microduck.companion.core.FaceGazeConfig
import org.microduck.companion.core.HardwareVerification
import org.microduck.companion.core.I18n
import org.microduck.companion.core.InstalledSkillRecord
import org.microduck.companion.core.KeystoreCredentialStore
import org.microduck.companion.core.LearnedObject
import org.microduck.companion.core.LearnedRoutine
import org.microduck.companion.core.LiveProvider
import org.microduck.companion.core.LiveVisionBridgeMode
import org.microduck.companion.core.LocalModelCatalog
import org.microduck.companion.core.LocalModelKind
import org.microduck.companion.core.LocalServerFlavor
import org.microduck.companion.core.ModelCapability
import org.microduck.companion.core.ModelDownloadState
import org.microduck.companion.core.ModelSelectionRef
import org.microduck.companion.core.OperatingLevel
import org.microduck.companion.core.PadButtonBinding
import org.microduck.companion.core.SpeechPlayActivity
import org.microduck.companion.core.SpeechPlayEngine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.microduck.companion.core.ParsedSetupCode
import org.microduck.companion.core.PetMood
import org.microduck.companion.core.ProviderConfig
import org.microduck.companion.core.ProviderKind
import org.microduck.companion.core.RobotSettingEntry
import org.microduck.companion.core.RobotSettingsCatalog
import org.microduck.companion.core.SavedDuckProfile
import org.microduck.companion.core.SettingSaveState
import org.microduck.companion.core.SkillCatalogItem
import org.microduck.companion.core.SkillCompatStatus
import org.microduck.companion.core.SkillOrigin
import org.microduck.companion.core.SshAudioBridgeInstaller
import org.microduck.companion.core.SupportedLanguage
import org.microduck.companion.core.TrackingOverlayState
import org.microduck.companion.core.VisualSequenceEditorStore
import org.microduck.companion.requestPinMicroduckShortcut
import kotlin.math.hypot

private data class DuckPalette(
  val name: String,
  val bg: Color,
  val surface: Color,
  val heroBg: Color,
  val heroFg: Color,
  val ink: Color,
  val subInk: Color,
  val shadow: Color,
  val heroShadow: Color,
  val primary: Color,
  val primaryFg: Color,
  val accent1: Color,
  val accent2: Color,
  val accent3: Color,
  val accent4: Color,
  val mint: Color,
  val stop: Color,
  val radius: Dp,
  val isMemphis: Boolean,
)

/** Option C (Default): Memphis Synth-Pop Tactile — High Contrast AAA ink */
private val MemphisPalette = DuckPalette(
  name = "Memphis",
  bg = Color(0xFFF4EFE6),
  surface = Color(0xFFFFFFFF),
  heroBg = Color(0xFF1A142D),
  heroFg = Color(0xFFFFFFFF),
  ink = Color(0xFF111116),
  subInk = Color(0xFF332E45),
  shadow = Color(0xFF111116),
  heroShadow = Color(0xFFE62E83),
  primary = Color(0xFFFFE14D),
  primaryFg = Color(0xFF111116),
  accent1 = Color(0xFF38E8F8),
  accent2 = Color(0xFFE62E83),
  accent3 = Color(0xFFC4B0FF),
  accent4 = Color(0xFFFFE14D),
  mint = Color(0xFF3BE8A8),
  stop = Color(0xFFD91E36),
  radius = 12.dp,
  isMemphis = true,
)

/** Option B (1-Tap Switch in Settings): Pop-Art Sketchbook Light — High Contrast AAA ink */
private val SketchbookPalette = DuckPalette(
  name = "Sketch",
  bg = Color(0xFFFAF6EC),
  surface = Color(0xFFFFFFFF),
  heroBg = Color(0xFFFFD23F),
  heroFg = Color(0xFF111116),
  ink = Color(0xFF111116),
  subInk = Color(0xFF2E2B24),
  shadow = Color(0xFF111116),
  heroShadow = Color(0xFF111116),
  primary = Color(0xFF1D4ED8),
  primaryFg = Color(0xFFFFFFFF),
  accent1 = Color(0xFF3BE8A8),
  accent2 = Color(0xFFE84524),
  accent3 = Color(0xFFCDB4FF),
  accent4 = Color(0xFFFFD23F),
  mint = Color(0xFF3BE8A8),
  stop = Color(0xFFD91E36),
  radius = 10.dp,
  isMemphis = false,
)

private val GERMAN_TRICK_ACTIONS: List<Pair<String, String>> = listOf(
  "head_tilt" to "Kopf schief",
  "nod" to "Nicken",
  "shake_no" to "Kopfschütteln",
  "look_left" to "Links",
  "look_right" to "Rechts",
  "quack" to "Quaken",
  "happy" to "Freuen",
  "curious" to "Neugierig",
)

private fun actionCodeToGerman(code: String): String =
  GERMAN_TRICK_ACTIONS.firstOrNull { it.first == code.trim() }?.second ?: code

private fun providerShortLabel(pk: ProviderKind): String = when (pk) {
  ProviderKind.LOCAL -> "Lokal"
  ProviderKind.LOCAL_LAN -> "LAN"
  ProviderKind.GEMINI -> "Gemini"
  ProviderKind.OPENAI -> "OpenAI"
  ProviderKind.ANTHROPIC -> "Anthropic"
  ProviderKind.OPENROUTER -> "OpenRouter"
  ProviderKind.GROQ -> "Groq"
  ProviderKind.MISTRAL -> "Mistral"
}

private fun presetModelsForProvider(pk: ProviderKind): List<DiscoveredModel> = when (pk) {
  ProviderKind.LOCAL -> listOf(
    DiscoveredModel(pk, "gemma-4-e4b-it", "Gemma 4 E4B (Lokal)", setOf(ModelCapability.CHAT, ModelCapability.VISION), isCachedLocal = true),
    DiscoveredModel(pk, "gemma-4-e2b-it", "Gemma 4 E2B (Lokal)", setOf(ModelCapability.CHAT, ModelCapability.VISION), isCachedLocal = true),
  )
  ProviderKind.LOCAL_LAN -> listOf(
    DiscoveredModel(pk, "gemma4:e4b", "Ollama gemma4:e4b (LAN)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "qwen2.5-vl:7b", "Ollama qwen2.5-vl:7b (LAN)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
  ProviderKind.GEMINI -> listOf(
    DiscoveredModel(pk, "gemini-live-1", "Gemini Live 1 (Empfohlen · Stimme & Bewegung)", setOf(ModelCapability.REALTIME_AUDIO, ModelCapability.VISION)),
    DiscoveredModel(pk, "gemini-helium", "Gemini Helium (Mittlere Preisklasse · Vision/Chat)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "gemini-4-hydrogen", "Gemini 4 Hydrogen (Allrounder)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "gemini-4-neon", "Gemini 4 Neon (Kreativ)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite (Budget)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
  ProviderKind.OPENAI -> listOf(
    DiscoveredModel(pk, "gpt-realtime-2.1-mini", "OpenAI Realtime 2.1 Mini", setOf(ModelCapability.REALTIME_AUDIO)),
    DiscoveredModel(pk, "gpt-realtime-2.1", "OpenAI Realtime 2.1", setOf(ModelCapability.REALTIME_AUDIO)),
    DiscoveredModel(pk, "gpt-4o", "GPT-4o (Stabil · Vision & Chat)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "gpt-4o-mini", "GPT-4o mini (Schnell & Günstig)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "o4-mini", "o4-mini (Reasoning & Vision)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
  ProviderKind.ANTHROPIC -> listOf(
    DiscoveredModel(pk, "claude-sonnet-4-6", "Claude Sonnet 4.6", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "claude-haiku-4-5", "Claude Haiku 4.5", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
  ProviderKind.OPENROUTER -> listOf(
    DiscoveredModel(pk, "google/gemini-3.8-flash", "OR · Gemini 3.8 Flash", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "anthropic/claude-sonnet-4.6", "OR · Claude Sonnet 4.6", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
  ProviderKind.GROQ -> listOf(
    DiscoveredModel(pk, "meta-llama/llama-4-scout-17b-16e-instruct", "Llama 4 Scout (Vision)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "llama-3.3-70b-versatile", "Llama 3.3 70B", setOf(ModelCapability.CHAT)),
  )
  ProviderKind.MISTRAL -> listOf(
    DiscoveredModel(pk, "mistral-small-latest", "Mistral Small (EU)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
    DiscoveredModel(pk, "pixtral-large-latest", "Pixtral Large (Vision EU)", setOf(ModelCapability.CHAT, ModelCapability.VISION)),
  )
}

@Composable
fun MainScreen(
  onItemClick: (NavKey) -> Unit,
  modifier: Modifier = Modifier,
  viewModel: MicroduckViewModel = viewModel(),
) {
  val uiState by viewModel.state.collectAsStateWithLifecycle()
  MicroduckAppScaffold(
    state = uiState,
    i18n = viewModel.i18n,
    onSelectLanguage = viewModel::setLanguage,
    sshInstaller = viewModel.sshInstaller,
    credentialStore = viewModel.credentialStore,
    onToggleTheme = viewModel::toggleUiTheme,
    onDiagnosticClick = viewModel::onDiagnosticCheckClick,
    onStop = viewModel::sendStop,
    onUtterance = { viewModel.sendUtterance(it) },
    onDuFlexProbe = viewModel::runDuFlexProbe,
    onToggleSensor = viewModel::toggleSensor,
    onSetLevel = viewModel::setOperatingLevel,
    onConfirmWalking = viewModel::confirmAndEnableWalking,
    onToggleHandover = viewModel::toggleHostHandover,
    onProposeRoutine = viewModel::proposeRoutine,
    onDeleteRoutine = viewModel::deleteRoutine,
    onLearnObject = viewModel::learnObject,
    onDeleteObject = viewModel::deleteObject,
    onTrainPersonPhotos = viewModel::trainPersonFromPhotos,
    onTestPersonPhoto = viewModel::testFaceRecognitionFromPhoto,
    onDeletePerson = viewModel::deletePerson,
    onGameAction = viewModel::runGameAction,
    onSelectModel = viewModel::selectModel,
    onAddCustomModel = viewModel::addCustomModel,
    onSaveApiKey = viewModel::saveApiKey,
    onSafUri = viewModel::onSafModelSelected,
    onSelectCachedLiteRt = viewModel::selectCachedLiteRtModel,
    onClearLiteRtCache = viewModel::clearCachedLiteRtModels,
    onStartLocalModelDownload = viewModel::startLocalModelDownload,
    onCancelLocalModelDownload = viewModel::cancelLocalModelDownload,
    onDeleteLocalModel = viewModel::deleteLocalModel,
    onActivateLocalModel = viewModel::activateLocalModel,
    onRefreshLocalModels = viewModel::refreshLocalModelCatalog,
    onTtsProbe = viewModel::runOfflineTtsProbe,
    onSelectDeVoice = viewModel::selectGermanVoice,
    onPreviewDeVoice = viewModel::previewGermanVoice,
    onSwitchTalkMode = viewModel::switchTalkMode,
    onToggleAudioRoute = viewModel::toggleAudioRoute,
    onReconnectDuckAudio = viewModel::reconnectDuckAudio,
    onTestDuckSpeaker = viewModel::testDuckSpeaker,
    onSetVolume = { pct, commit -> viewModel.setDuckVolume(pct, commit) },
    onTalkTrigger = viewModel::onTalkTrigger,
    onToggleHandsFree = viewModel::toggleHandsFreeDialog,
    onBuiltinSkill = viewModel::triggerBuiltinSkill,
    onStopPlayModes = viewModel::stopPlayModes,
    onHeadSteer = viewModel::sendHeadSteer,
    onDriveSteer = viewModel::sendDriveSteer,
    onGemmaVisionPhoto = viewModel::askGemmaVisionOnPhoto,
    onSavePairing = viewModel::saveRobotPairing,
    onConnectDuck = viewModel::connectToRealDuck,
    onDisconnectDuck = { viewModel.disconnectFromRealDuck() },
    onReopenMedia = viewModel::reopenLiveMediaStream,
    onProbeLan = viewModel::probeRobotLan,
    onCompleteOnboarding = viewModel::completeOnboarding,
    onReopenOnboarding = viewModel::reopenOnboarding,
    onScanLan = viewModel::scanLanForDucks,
    onSelectDiscoveredDuck = viewModel::selectDiscoveredDuck,
    onQrCodeScanned = viewModel::onQrSetupCodeScanned,
    onRunPortDiagnostics = viewModel::runPortDiagnostics,
    onAudioBridgeStatusChanged = viewModel::onAudioBridgeStatusChanged,
    onSaveProviderConfig = viewModel::saveProviderConfig,
    onSaveProviderApiKey = viewModel::saveProviderApiKey,
    onTestProvider = viewModel::testProviderAndFetchModels,
    onSelectVoiceChatModel = viewModel::selectVoiceChatModel,
    onSelectVisionModel = viewModel::selectVisionModel,
    onSetLiveVisionBridge = viewModel::setLiveVisionBridgeMode,
    webRtcController = viewModel.webRtcController,
    onWebRtcPhase = viewModel::onWebRtcPhase,
    onWebRtcControlLine = viewModel::onWebRtcControlLine,
    onLiveCameraFrame = viewModel::onLiveCameraFrameCaptured,
    onExportSync = viewModel::exportSync,
    onImportSync = viewModel::importSync,
    onMarkOfflineCard = viewModel::markOfflineCard,
    onToggleExpertSettings = viewModel::toggleExpertSettingsMode,
    onRefreshCapabilities = viewModel::refreshCapabilitiesAndSkills,
    onApplyRobotSetting = { k, v, confirmed -> viewModel.applyRobotSetting(k, v, confirmed) },
    onResetRobotSetting = viewModel::resetRobotSetting,
    onSwitchDuck = viewModel::switchSavedDuck,
    onDeleteDuck = viewModel::deleteSavedDuck,
    buildRobotctlCommand = viewModel::buildRobotctlCommand,
    onSelectAttentionMode = viewModel::setAttentionMode,
    onUpdateFaceGazeConfig = viewModel::updateFaceGazeConfig,
    onResetFaceGazeNeutral = viewModel::resetFaceGazeNeutral,
    onRefreshSkillCatalog = viewModel::refreshSkillCatalog,
    onToggleCommunityOptIn = viewModel::toggleCommunitySkillsOptIn,
    onInstallHubSkill = viewModel::installHubSkill,
    onUninstallSkill = viewModel::uninstallSkill,
    onExecuteSkill = viewModel::executeInstalledSkill,
    onToggleFavoriteSkill = viewModel::toggleFavoriteSkill,
    onImportLocalOnnxUri = viewModel::importLocalOnnxUri,
    onImportFromHfRepo = viewModel::importFromHfRepo,
    onSaveSequence = viewModel::saveCustomSequence,
    onDeleteSequence = viewModel::deleteCustomSequence,
    onRunSequence = viewModel::runCustomSequence,
    onStopSequence = viewModel::stopCustomSequence,
    onSelectDpadMode = viewModel::selectDpadMode,
    onBindPadButton = viewModel::bindPadButton,
    onResetPadButton = viewModel::resetPadButton,
    onResetAllPadButtons = viewModel::resetAllPadButtons,
    onRefreshPadBindings = viewModel::refreshPadBindings,
    onApplyControllerProfile = viewModel::applyControllerProfile,
    onCreateControllerProfile = viewModel::createControllerProfile,
    onDeleteControllerProfile = viewModel::deleteControllerProfile,
    onTriggerCoordinatedGrab = viewModel::triggerCoordinatedGrab,
    onTriggerOpenBeak = viewModel::triggerOpenBeak,
    onTogglePocketMode = viewModel::togglePocketMode,
    onSetAutoReconnect = viewModel::setAutoReconnect,
    onCancelAutoReconnect = viewModel::cancelAutoReconnect,
    onToggleProactivePet = viewModel::toggleProactivePet,
    onRunProactivePetTickNow = viewModel::runProactivePetTickNow,
    onAddEpisodicMemory = { summary, person, obj -> viewModel.addEpisodicMemory(summary, person, obj) },
    onDeleteEpisodicMemory = viewModel::deleteEpisodicMemory,
    onLearnVisualObjectFromPhoto = viewModel::learnVisualObjectFromPhoto,
    onRecognizeVisualObjectFromPhoto = viewModel::recognizeVisualObjectFromPhoto,
    onSaveUnifiedTrick = viewModel::saveUnifiedTrick,
    onStartSpeechPlay = viewModel::startSpeechPlay,
    onNextSpeechPlayPrompt = viewModel::nextSpeechPlayPrompt,
    onPraiseSpeechPlay = viewModel::praiseSpeechPlay,
    modifier = modifier,
  )
}

/** Fully stateful overload for deterministic Jetpack Compose Click-Path Tests (zero hardware/network). */
@Composable
internal fun MainScreen(data: List<String>, modifier: Modifier = Modifier) {
  var state by remember {
    mutableStateOf(
      MicroduckUiState(
        savedDucks = listOf(
          SavedDuckProfile(id = "duck_alpha", name = "Ente Alpha", ip = "192.168.1.42", robotId = "alpha"),
          SavedDuckProfile(id = "duck_beta", name = "Ente Beta", ip = "192.168.1.43", robotId = "beta"),
        ),
        activeDuckId = "duck_alpha",
        robotSettings = RobotSettingsCatalog.allDefinitions.map { def ->
          RobotSettingEntry(def = def, value = def.defaultValue, saveState = SettingSaveState.IDLE)
        },
        catalogItems = listOf(
          SkillCatalogItem(
            repoId = "pollen-robotics/microduck-object-grasp-v2",
            name = "object-grasp-v2",
            author = "pollen-robotics",
            descriptionDe = "Offizielle Greif-Policy mit Mund-Steuerung (API 3).",
            category = "Greifen",
            sha = "abc1234",
            downloads = 128,
            likes = 24,
            lastModified = "2026-12-01",
            license = "apache-2.0",
            previewUrl = null,
            onnxFilename = "policy.onnx",
            onnxSizeBytes = 1_200_000L,
            onnxSha256 = null,
            manifest = null,
            origin = SkillOrigin.OFFICIAL,
            compatStatus = SkillCompatStatus.COMPATIBLE,
            compatReasonDe = "Kompatibel mit Model-API 3",
            hwVerification = HardwareVerification.TESTED_ON_HARDWARE,
            hasForbiddenFiles = false,
          ),
          SkillCatalogItem(
            repoId = "fffiloni/microduck-polite-bow-b1d864",
            name = "polite-bow",
            author = "fffiloni",
            descriptionDe = "Höfliche Verbeugung aus der Community.",
            category = "Begrüßung",
            sha = "def5678",
            downloads = 64,
            likes = 12,
            lastModified = "2026-11-20",
            license = "mit",
            previewUrl = null,
            onnxFilename = "policy.onnx",
            onnxSizeBytes = 900_000L,
            onnxSha256 = null,
            manifest = null,
            origin = SkillOrigin.COMMUNITY,
            compatStatus = SkillCompatStatus.COMPATIBLE,
            compatReasonDe = "Kompatibel (Community)",
            hwVerification = HardwareVerification.SIMULATION_ONLY,
            hasForbiddenFiles = false,
          ),
        ),
        customSequences = listOf(VisualSequenceEditorStore.defaultProfessorTemplate()),
        speechPlayDisclaimer = SpeechPlayEngine.DISCLAIMERS.getValue(SupportedLanguage.DE),
      )
    )
  }
  var pendingPair by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
  val testWebRtc = remember { DuckWebRtcController() }
  val testSpeechPlay = remember { SpeechPlayEngine() }
  val testContext = LocalContext.current
  val testI18n = remember(testContext) { I18n.fromAssets(testContext, SupportedLanguage.DE) }
  MicroduckAppScaffold(
    state = state,
    i18n = testI18n,
    onSelectLanguage = { lang ->
      testI18n.setLanguage(lang)
      state = state.copy(language = lang, lastDecision = testI18n.tFor(lang, "settings.language_changed", "language" to lang.nativeName))
    },
    sshInstaller = null,
    credentialStore = null,
    onToggleTheme = {
      state = state.copy(uiTheme = if (state.uiTheme == "memphis") "sketchbook" else "memphis")
    },
    onDiagnosticClick = { state = state.copy(diagnosticClicks = state.diagnosticClicks + 1) },
    onStop = {
      state = state.copy(
        liveConnected = false,
        localListening = false,
        localSpeaking = false,
        handsFreeDialog = false,
        activePlayMode = "Kein Spielmodus aktiv",
        lastDecision = "STOPP ausgelöst.",
        lastReply = "Stopp gesendet.",
      )
    },
    onUtterance = { txt ->
      if (txt.equals("Genau so", ignoreCase = true) && pendingPair != null) {
        val (phrase, acts) = pendingPair!!
        val nr = LearnedRoutine(id = "r-$phrase", triggerPhrase = phrase, actions = acts)
        state = state.copy(
          routines = state.routines.filter { it.id != nr.id } + nr,
          pendingRoutineText = null,
          lastReply = "Gemerkt! Bei „$phrase“ mache ich: ${acts.joinToString(", ")}.",
        )
        pendingPair = null
      } else {
        state = state.copy(lastReply = "Aktion: $txt")
      }
    },
    onDuFlexProbe = { state = state.copy(lastReply = "DuFlex geprüft.") },
    onToggleSensor = { which ->
      state = when (which) {
        "camera" -> state.copy(cameraEnabled = !state.cameraEnabled)
        "speech" -> state.copy(speechEnabled = !state.speechEnabled)
        "personRec" -> state.copy(personRecognitionEnabled = !state.personRecognitionEnabled)
        "guest" -> state.copy(guestMode = !state.guestMode)
        "cloud" -> state.copy(allowCloud = !state.allowCloud)
        "dev" -> state.copy(devMode = !state.devMode)
        else -> state
      }
    },
    onSetLevel = { lvl, ok ->
      state = state.copy(
        operatingLevel = lvl,
        floorAndGamepadConfirmed = ok || lvl.level >= OperatingLevel.SUPERVISED_PLAY.level,
      )
    },
    onConfirmWalking = {
      state = state.copy(
        operatingLevel = OperatingLevel.SUPERVISED_PLAY,
        floorAndGamepadConfirmed = true,
        lastReply = "Laufen freigegeben!",
      )
    },
    onToggleHandover = { state = state.copy(hostOwnsControl = !state.hostOwnsControl) },
    onProposeRoutine = { phrase, csv ->
      val acts = csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
      if (phrase.isNotBlank() && acts.isNotEmpty()) {
        pendingPair = phrase.trim() to acts
        state = state.copy(pendingRoutineText = "Vorschau „${phrase.trim()}“ → ${acts.joinToString(", ")}")
      }
    },
    onDeleteRoutine = { id -> state = state.copy(routines = state.routines.filter { it.id != id }) },
    onLearnObject = { label ->
      val clean = label.trim()
      if (clean.isNotEmpty()) {
        val obj = LearnedObject(id = "o-$clean", label = clean, category = "objekt", modelVersion = "v1", views = listOf(listOf(0.5)))
        state = state.copy(objects = state.objects.filter { it.id != obj.id } + obj)
      }
    },
    onDeleteObject = { id -> state = state.copy(objects = state.objects.filter { it.id != id }) },
    onTrainPersonPhotos = { _, _, _ -> },
    onTestPersonPhoto = {},
    onDeletePerson = { id -> state = state.copy(persons = state.persons.filter { it.id != id }) },
    onGameAction = { act ->
      val out = when (act) {
        "missing_start" -> "Merke dir: Häferl, Schlüssel, Stift."
        "missing_eval" -> "Es fehlt: Schlüssel!"
        "mug_start" -> "Such dein Lieblingshäferl links!"
        "copy_start" -> "Runde 1: Kopf schief!"
        else -> "Spiel aktiv."
      }
      state = state.copy(gameOutput = out)
    },
    onSelectModel = { id -> state = state.copy(selectedModelId = id) },
    onAddCustomModel = { _, _, _ -> },
    onSaveApiKey = { prov, key ->
      val pk = ProviderKind.fromCode(prov)
      val nextMap = if (pk != null) state.apiKeysMasked + (pk to if (key.isNotBlank()) "gesichert" else "") else state.apiKeysMasked
      state = state.copy(
        geminiKeyMasked = if (prov == "gemini") (if (key.isNotBlank()) "gesichert" else "") else state.geminiKeyMasked,
        openaiKeyMasked = if (prov == "openai") (if (key.isNotBlank()) "gesichert" else "") else state.openaiKeyMasked,
        apiKeysMasked = nextMap,
      )
    },
    onSafUri = {},
    onSelectCachedLiteRt = {},
    onClearLiteRtCache = {},
    onStartLocalModelDownload = { modelId, consent ->
      if (consent) {
        val m = LocalModelCatalog.findById(modelId)
        if (m != null) {
          state = state.copy(
            localModelStates = state.localModelStates.map {
              if (it.modelId == modelId) {
                it.copy(
                  installed = true,
                  installedBytes = m.expectedBytes,
                  downloading = false,
                  downloadedBytes = m.expectedBytes,
                  totalBytes = m.expectedBytes,
                  progressPct = 100,
                  statusMessage = "Installiert & bereit (${LocalModelCatalog.formatSizeDe(m.expectedBytes)})",
                  error = null,
                )
              } else {
                it
              }
            },
            activeLiteRtModelName = if (m.kind == LocalModelKind.LLM_LITERT) m.fileName else state.activeLiteRtModelName,
            lastReply = "✓ ${m.titleDe} heruntergeladen & automatisch eingebunden!",
          )
        }
      }
    },
    onCancelLocalModelDownload = {},
    onDeleteLocalModel = { modelId ->
      val m = LocalModelCatalog.findById(modelId)
      if (m != null) {
        state = state.copy(
          localModelStates = state.localModelStates.map {
            if (it.modelId == modelId) {
              it.copy(
                installed = false,
                installedBytes = 0L,
                downloading = false,
                downloadedBytes = 0L,
                progressPct = 0,
                statusMessage = "Nicht heruntergeladen (${LocalModelCatalog.formatSizeDe(m.expectedBytes)})",
                error = null,
              )
            } else {
              it
            }
          },
        )
      }
    },
    onActivateLocalModel = { modelId ->
      val m = LocalModelCatalog.findById(modelId)
      if (m != null) {
        state = state.copy(
          activeLiteRtModelName = if (m.kind == LocalModelKind.LLM_LITERT) m.fileName else state.activeLiteRtModelName,
          lastReply = "✓ ${m.titleDe} als lokales KI-Modell aktiviert!",
        )
      }
    },
    onRefreshLocalModels = {},
    onTtsProbe = { state = state.copy(ttsProbeStatus = "Offline-TTS OK (Test)") },
    onSelectDeVoice = { v -> state = state.copy(selectedDeVoice = v) },
    onPreviewDeVoice = {},
    onSwitchTalkMode = { mode ->
      state = when (mode) {
        "gemini" -> state.copy(allowCloud = true, liveProvider = LiveProvider.GEMINI_LIVE)
        "openai" -> state.copy(allowCloud = true, liveProvider = LiveProvider.OPENAI_REALTIME)
        else -> state.copy(allowCloud = false)
      }
    },
    onToggleAudioRoute = { which ->
      state = when (which) {
        "mic" -> state.copy(useDuckMic = !state.useDuckMic)
        "speaker" -> state.copy(useDuckSpeaker = !state.useDuckSpeaker)
        else -> state
      }
    },
    onReconnectDuckAudio = {},
    onTestDuckSpeaker = { state = state.copy(lastDecision = "Test-Ton auf Enten-Lautsprecher (Test).") },
    onSetVolume = { pct, _ -> state = state.copy(duckVolumePct = pct.coerceIn(0, 100)) },
    onTalkTrigger = { state = state.copy(localListening = !state.localListening) },
    onToggleHandsFree = { state = state.copy(handsFreeDialog = !state.handsFreeDialog) },
    onBuiltinSkill = { sk ->
      val modeLbl = when (sk) {
        "theremin" -> "Theremin aktiv"
        "laser" -> "Laser-Verfolgung"
        "soccer" -> "Fußball (Hand)"
        "soccer_auto" -> "Fußball (Auto)"
        "autonomous" -> "Erkunden aktiv"
        else -> state.activePlayMode
      }
      state = state.copy(activePlayMode = modeLbl, lastReply = "Modus: $sk")
    },
    onStopPlayModes = { state = state.copy(activePlayMode = "Kein Spielmodus aktiv", lastReply = "Spielmodus gestoppt.") },
    onHeadSteer = { _, _ -> },
    onDriveSteer = { _, _ -> },
    onGemmaVisionPhoto = {},
    onSavePairing = { n, ip, _ -> state = state.copy(robotName = n, robotIp = ip) },
    onConnectDuck = {},
    onDisconnectDuck = {},
    onReopenMedia = {},
    onProbeLan = {},
    onCompleteOnboarding = { state = state.copy(onboardingCompleted = true) },
    onReopenOnboarding = { state = state.copy(onboardingCompleted = false) },
    onScanLan = {
      state = state.copy(
        discoveredDucks = listOf(
          DiscoveredDuck("Demo-Ente", "192.168.1.42", port9444Open = true, port9443Open = true, port9446Open = false, source = "mDNS"),
        ),
      )
    },
    onSelectDiscoveredDuck = { d -> state = state.copy(robotName = d.name, robotIp = d.ip) },
    onQrCodeScanned = { p -> state = state.copy(hasSetupCode = true, setupCodeRobotId = p.robotId) },
    onRunPortDiagnostics = {},
    onAudioBridgeStatusChanged = { running -> state = state.copy(audioBridgeReachable = running) },
    onSaveProviderConfig = { cfg -> state = state.copy(providerConfigs = state.providerConfigs + (cfg.provider to cfg)) },
    onSaveProviderApiKey = { pk, key ->
      val masked = if (key.isNotBlank()) "gesichert" else ""
      state = state.copy(
        apiKeysMasked = state.apiKeysMasked + (pk to masked),
        geminiKeyMasked = if (pk == ProviderKind.GEMINI) masked else state.geminiKeyMasked,
        openaiKeyMasked = if (pk == ProviderKind.OPENAI) masked else state.openaiKeyMasked,
      )
    },
    onTestProvider = { pk ->
      val presets = presetModelsForProvider(pk)
      val res = ConnectionTestResult(
        ok = true,
        provider = pk,
        messageDe = "Verbunden (Test) · ${presets.size} Modelle geladen (12 ms).",
        latencyMs = 12L,
        models = presets,
      )
      state = state.copy(
        connectionResults = state.connectionResults + (pk to res),
        discoveredModels = state.discoveredModels + (pk to presets),
      )
    },
    onSelectVoiceChatModel = { ref, isRt ->
      state = state.copy(
        routing = if (isRt) {
          state.routing.copy(voiceLiveModel = ref, useRealtimeVoiceWhenAvailable = true)
        } else {
          state.routing.copy(chatModel = ref, useRealtimeVoiceWhenAvailable = false)
        },
      )
    },
    onSelectVisionModel = { ref -> state = state.copy(routing = state.routing.copy(visionModel = ref)) },
    onSetLiveVisionBridge = { mode -> state = state.copy(routing = state.routing.copy(liveVisionBridge = mode)) },
    webRtcController = testWebRtc,
    onWebRtcPhase = { _, _ -> },
    onWebRtcControlLine = {},
    onLiveCameraFrame = { _, _ -> },
    onExportSync = { pass ->
      if (pass.trim().length < 6) {
        state = state.copy(syncOutput = "Export-Fehler: Passwort muss mindestens 6 Zeichen lang sein.")
        ""
      } else {
        val sample = "mduck-v1-encrypted-test-bundle"
        state = state.copy(syncOutput = "Verschlüsselter Export erstellt (${sample.length} Zeichen, ohne API-/Roboterschlüssel & Biometrie).")
        sample
      }
    },
    onImportSync = { env, pass ->
      state = state.copy(
        syncOutput = if (env.isNotBlank() && pass.trim().length >= 6) "Import geprüft (Test)." else "Import-Fehler: Ungültige Eingabe.",
      )
    },
    onMarkOfflineCard = { k, v -> state = state.copy(offlineCardNotes = state.offlineCardNotes + (k to v)) },
    onToggleExpertSettings = { state = state.copy(expertSettingsMode = !state.expertSettingsMode) },
    onRefreshCapabilities = { state = state.copy(lastDecision = "Fähigkeiten neu gelesen.") },
    onApplyRobotSetting = { k, v, _ ->
      state = state.copy(
        robotSettings = state.robotSettings.map { e ->
          if (e.def.key == k) e.copy(value = v, saveState = SettingSaveState.CONFIRMED) else e
        },
        lastDecision = "Einstellung $k = $v gespeichert.",
      )
    },
    onResetRobotSetting = { k ->
      state = state.copy(
        robotSettings = state.robotSettings.map { e ->
          if (e.def.key == k) e.copy(value = e.def.defaultValue, saveState = SettingSaveState.IDLE) else e
        },
      )
    },
    onSwitchDuck = { duckId ->
      val prof = state.savedDucks.firstOrNull { it.id == duckId }
      state = state.copy(activeDuckId = duckId, robotName = prof?.name ?: state.robotName)
    },
    onDeleteDuck = { duckId ->
      val rem = state.savedDucks.filterNot { it.id == duckId }
      state = state.copy(savedDucks = rem, activeDuckId = rem.firstOrNull()?.id ?: "default")
    },
    buildRobotctlCommand = { k, v -> "sudo robotctl configure $k $v" },
    onSelectAttentionMode = { mode, walkOk ->
      if (!mode.requiresWalkConfirm || walkOk) {
        state = state.copy(
          attentionMode = mode,
          trackingOverlay = TrackingOverlayState(
            mode = mode,
            statusDe = "Modus „${mode.labelDe}“ aktiv.",
            isSearching = mode != AttentionMode.OFF,
          ),
        )
      }
    },
    onUpdateFaceGazeConfig = { cfg -> state = state.copy(faceGazeConfig = cfg) },
    onResetFaceGazeNeutral = { state = state.copy(lastDecision = "Blick neutralisiert.") },
    onRefreshSkillCatalog = { state = state.copy(catalogError = null) },
    onToggleCommunityOptIn = { opt -> state = state.copy(communitySkillsOptIn = opt) },
    onInstallHubSkill = { item, _, _ ->
      val rec = InstalledSkillRecord(
        skillId = item.name,
        repoId = item.repoId,
        name = item.name,
        origin = item.origin,
        entryPose = "standing",
        kind = "episodic",
        modelApi = 3,
        installedAtMs = 1L,
        onnxSha256 = null,
      )
      state = state.copy(
        installedSkills = state.installedSkills.filterNot { it.skillId == rec.skillId } + rec,
        lastReply = "Skill „${rec.name}“ installiert.",
      )
    },
    onUninstallSkill = { name ->
      state = state.copy(installedSkills = state.installedSkills.filterNot { it.skillId == name })
    },
    onExecuteSkill = { skill, _ -> state = state.copy(lastReply = "Skill „${skill.name}“ ausgeführt.") },
    onToggleFavoriteSkill = { id ->
      val next = if (id in state.favoriteSkills) state.favoriteSkills - id else state.favoriteSkills + id
      state = state.copy(favoriteSkills = next)
    },
    onImportLocalOnnxUri = {},
    onImportFromHfRepo = { repo -> state = state.copy(lastReply = "HF-Import geprüft: $repo") },
    onSaveSequence = { seq ->
      state = state.copy(
        customSequences = state.customSequences.filterNot { it.id == seq.id } + seq,
        lastReply = "Ablauf „${seq.name}“ gespeichert.",
      )
    },
    onDeleteSequence = { id ->
      state = state.copy(customSequences = state.customSequences.filterNot { it.id == id })
    },
    onRunSequence = { seq -> state = state.copy(activeSequenceId = seq.id, lastReply = "Ablauf „${seq.name}“ läuft.") },
    onStopSequence = { state = state.copy(activeSequenceId = null, lastReply = "Ablauf gestoppt.") },
    onSelectDpadMode = { m -> state = state.copy(activeDpadMode = m) },
    onBindPadButton = { btn, skill ->
      state = state.copy(
        padBindings = state.padBindings.map {
          if (it.button == btn) it.copy(skill = skill, overridden = true) else it
        },
      )
    },
    onResetPadButton = { btn ->
      val def = ControllerSpecCatalog.defaultBindings[btn] ?: ""
      state = state.copy(
        padBindings = state.padBindings.map {
          if (it.button == btn) it.copy(skill = def, overridden = false) else it
        },
      )
    },
    onResetAllPadButtons = {
      state = state.copy(
        padBindings = ControllerSpecCatalog.bindableLogicalKeys.map { k ->
          PadButtonBinding(button = k, skill = ControllerSpecCatalog.defaultBindings[k] ?: "")
        },
      )
    },
    onRefreshPadBindings = {},
    onApplyControllerProfile = { prof ->
      state = state.copy(
        padBindings = ControllerSpecCatalog.bindableLogicalKeys.map { k ->
          val sk = prof.bindings[k] ?: ""
          PadButtonBinding(button = k, skill = sk, overridden = sk != (ControllerSpecCatalog.defaultBindings[k] ?: ""))
        },
      )
    },
    onCreateControllerProfile = { name ->
      val id = "custom_${state.controllerProfiles.size}"
      val map = state.padBindings.associate { it.button to it.skill }
      state = state.copy(controllerProfiles = state.controllerProfiles + ControllerProfile(id, name, map, isBuiltIn = false))
    },
    onDeleteControllerProfile = { id ->
      state = state.copy(controllerProfiles = state.controllerProfiles.filterNot { it.id == id && !it.isBuiltIn })
    },
    onTriggerCoordinatedGrab = { state = state.copy(lastReply = "Aufheben (ground_pick) gestartet.") },
    onTriggerOpenBeak = { state = state.copy(lastReply = "Schnabel geöffnet.") },
    onTogglePocketMode = {
      val nextActive = !state.pocketModeActive
      state = state.copy(
        pocketModeActive = nextActive,
        pocketStatusDe = if (nextActive) "Pocket-Modus aktiv · wartet auf Wake-Word" else "Pocket-Modus aus",
      )
    },
    onSetAutoReconnect = { enabled ->
      state = state.copy(
        connectionSupervisor = state.connectionSupervisor.copy(autoReconnectEnabled = enabled),
      )
    },
    onCancelAutoReconnect = {
      state = state.copy(
        connectionSupervisor = state.connectionSupervisor.copy(
          phase = ConnectionPhase.IDLE,
          attempt = 0,
          nextRetryDelayMs = 0L,
        ),
      )
    },
    onToggleProactivePet = { enabled ->
      state = state.copy(
        proactivePetEnabled = enabled,
        lastProactiveNote = if (enabled) {
          "Lebendiges Haustier aktiv (sanfte Impulse, niemals Laufen)."
        } else {
          "Lebendiges Haustier pausiert."
        },
      )
    },
    onRunProactivePetTickNow = {
      state = state.copy(lastProactiveNote = "Sanfte Kopfneigung geprüft.")
    },
    onAddEpisodicMemory = { summary, person, obj ->
      val clean = summary.trim()
      if (clean.isNotEmpty()) {
        val ep = EpisodicMemory(
          id = "ep_${UUID.randomUUID().toString().take(8)}",
          timestampMs = System.currentTimeMillis(),
          summary = clean,
          personName = person.trim().takeIf { it.isNotEmpty() },
          objectLabel = obj.trim().takeIf { it.isNotEmpty() },
        )
        state = state.copy(
          episodes = listOf(ep) + state.episodes,
          lastReply = "Erlebnis gespeichert: „$clean“.",
        )
      }
    },
    onDeleteEpisodicMemory = { id ->
      state = state.copy(episodes = state.episodes.filterNot { it.id == id })
    },
    onLearnVisualObjectFromPhoto = { label, _ ->
      val clean = label.trim().ifEmpty { "Objekt" }
      state = state.copy(
        visualObjectProfilesCount = state.visualObjectProfilesCount + 1,
        visualObjectStatus = "„$clean“ offline visuell gelernt (< 15 ms, Test).",
      )
    },
    onRecognizeVisualObjectFromPhoto = { _ ->
      state = state.copy(visualObjectStatus = "Offline-Objekterkennung abgeschlossen (< 15 ms, Test).")
    },
    onSaveUnifiedTrick = { seq, voiceTrigger, padButton ->
      val cleanTrigger = voiceTrigger.trim()
      val nextRoutines = if (cleanTrigger.isNotEmpty()) {
        val r = LearnedRoutine(
          id = "seq-${seq.id}",
          triggerPhrase = cleanTrigger,
          actions = seq.steps.map { it.action },
          source = "unified_trick",
          controllerButton = padButton?.trim()?.takeIf { it.isNotEmpty() },
        )
        state.routines.filterNot { it.id == r.id } + r
      } else {
        state.routines
      }
      state = state.copy(
        customSequences = state.customSequences.filterNot { it.id == seq.id } + seq,
        routines = nextRoutines,
        lastReply = "Trick „${seq.name}“ gespeichert${if (cleanTrigger.isNotEmpty()) " (+ Sprach-Trigger „$cleanTrigger“)" else ""}.",
      )
    },
    onStartSpeechPlay = { act ->
      val card = testSpeechPlay.startActivity(act, state.language)
      val prompt = "${card.title}: ${card.promptText}"
      state = state.copy(
        speechPlayActivity = act,
        speechPlayPrompt = prompt,
        speechPlayDisclaimer = card.disclaimer,
        lastReply = prompt,
      )
    },
    onNextSpeechPlayPrompt = {
      val act = state.speechPlayActivity ?: SpeechPlayActivity.VOCAB_EXPLORER
      val card = if (state.speechPlayActivity == null) {
        testSpeechPlay.startActivity(act, state.language)
      } else {
        testSpeechPlay.nextCard(language = state.language)
      }
      val prompt = "${card.title}: ${card.promptText}"
      state = state.copy(
        speechPlayActivity = card.activity,
        speechPlayPrompt = prompt,
        speechPlayDisclaimer = card.disclaimer,
        lastReply = prompt,
      )
    },
    onPraiseSpeechPlay = {
      state = state.copy(lastReply = "Brav gemacht! Die Ente nickt fröhlich.")
    },
    modifier = modifier,
  )
}

@Composable
private fun StickerCard(
  pal: DuckPalette,
  modifier: Modifier = Modifier,
  bgColor: Color = pal.surface,
  shadowColor: Color = pal.shadow,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(end = 4.dp, bottom = 4.dp)
      .drawBehind {
        val off = 4.dp.toPx()
        val r = pal.radius.toPx()
        drawRoundRect(
          color = shadowColor,
          topLeft = Offset(off, off),
          size = size,
          cornerRadius = CornerRadius(r, r),
        )
      }
      .background(bgColor, shape)
      .border(2.5.dp, pal.ink, shape)
      .padding(14.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
    content = content,
  )
}

@Composable
private fun CollapsibleAccordionCard(
  title: String,
  summary: String,
  expanded: Boolean,
  onToggle: () -> Unit,
  pal: DuckPalette,
  headerTag: String,
  contentTag: String,
  bgColor: Color = pal.surface,
  content: @Composable ColumnScope.() -> Unit,
) {
  val shape = RoundedCornerShape(pal.radius)
  Column(
    modifier = Modifier
      .fillMaxWidth()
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
      .background(if (expanded) bgColor else pal.surface, shape)
      .border(2.5.dp, pal.ink, shape),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .testTag(headerTag)
        .clickable(onClick = onToggle)
        .padding(horizontal = 14.dp, vertical = 12.dp),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
        Text(
          summary,
          fontSize = 12.sp,
          fontWeight = FontWeight.SemiBold,
          color = pal.subInk,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.width(8.dp))
      Text(
        text = if (expanded) "▲" else "▼",
        fontSize = 13.sp,
        fontWeight = FontWeight.Black,
        color = pal.ink,
      )
    }
    if (expanded) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(2.dp)
          .background(pal.ink)
      )
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .testTag(contentTag)
          .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
      )
    }
  }
}

@Composable
private fun StickerButton(
  text: String,
  pal: DuckPalette,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  bg: Color = pal.surface,
  fg: Color = pal.ink,
  padV: Dp = 11.dp,
  padH: Dp = 12.dp,
  fontSizeSp: Int = 13,
  fillWidth: Boolean = false,
) {
  val shape = RoundedCornerShape(pal.radius)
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
      .background(bg, shape)
      .border(2.5.dp, pal.ink, shape)
      .clickable(onClick = onClick)
      .padding(horizontal = padH, vertical = padV),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = text.uppercase(),
      color = fg,
      fontWeight = FontWeight.ExtraBold,
      fontSize = fontSizeSp.sp,
      letterSpacing = 0.5.sp,
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

@Composable
private fun HighContrastField(
  value: String,
  onValueChange: (String) -> Unit,
  label: String,
  pal: DuckPalette,
  modifier: Modifier = Modifier,
  isPassword: Boolean = false,
  singleLine: Boolean = true,
) {
  OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    label = { Text(label, color = pal.subInk, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) },
    textStyle = TextStyle(color = pal.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    singleLine = singleLine,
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

@Composable
private fun HighContrastChip(
  selected: Boolean,
  label: String,
  pal: DuckPalette,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  FilterChip(
    selected = selected,
    onClick = onClick,
    modifier = modifier,
    label = {
      Text(
        text = label,
        color = if (selected) pal.primaryFg else pal.ink,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
      )
    },
    colors = FilterChipDefaults.filterChipColors(
      containerColor = Color.White,
      selectedContainerColor = pal.primary,
      labelColor = pal.ink,
      selectedLabelColor = pal.primaryFg,
    ),
    border = FilterChipDefaults.filterChipBorder(
      enabled = true,
      selected = selected,
      borderColor = pal.ink,
      selectedBorderColor = pal.ink,
      borderWidth = 2.dp,
      selectedBorderWidth = 2.dp,
    ),
  )
}

/** Unified, self-explanatory 3-Mode Strip used cleanly on ENTE & STEUERN. */
@Composable
private fun EverydayModeStripCard(
  level: OperatingLevel,
  pal: DuckPalette,
  i18n: I18n,
  language: SupportedLanguage,
  onSelectRuhe: () -> Unit,
  onSelectKopf: () -> Unit,
  onRequestLaufen: () -> Unit,
) {
  val isRuhe = level == OperatingLevel.DIAGNOSTIC
  val isKopf = level == OperatingLevel.SEATED_COMPANION
  val isLaufen = level.level >= OperatingLevel.SUPERVISED_PLAY.level
  val restLabel = if (language == SupportedLanguage.DE) "RUHE" else i18n.tFor(language, "duck_home.mode_rest")
  val headLabel = if (language == SupportedLanguage.DE) "KOPF" else i18n.tFor(language, "duck_home.mode_head")
  val walkLabel = if (language == SupportedLanguage.DE) "LAUFEN" else i18n.tFor(language, "duck_home.mode_walk")
  val explanation = when {
    isLaufen -> if (language == SupportedLanguage.DE) {
      "LAUFEN aktiv: Steht auf, läuft & spielt auf freiem Boden."
    } else {
      "${walkLabel.uppercase()}: ${i18n.tFor(language, "duck_home.mode_walk_desc")}"
    }
    isKopf -> if (language == SupportedLanguage.DE) {
      "KOPF aktiv: Schaut dich an, nickt & quakt im Sitzen."
    } else {
      "${headLabel.uppercase()}: ${i18n.tFor(language, "duck_home.mode_head_desc")}"
    }
    else -> if (language == SupportedLanguage.DE) {
      "RUHE aktiv: Spricht & sieht – alle Motoren bleiben aus."
    } else {
      "${restLabel.uppercase()}: ${i18n.tFor(language, "duck_home.mode_rest_desc")}"
    }
  }
  StickerCard(pal) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      StickerButton(
        text = "🔒 $restLabel",
        pal = pal,
        onClick = onSelectRuhe,
        bg = if (isRuhe) pal.primary else pal.surface,
        fg = if (isRuhe) pal.primaryFg else pal.ink,
        modifier = Modifier.weight(1f).testTag("mode_btn_ruhe"),
        fillWidth = true,
        padV = 9.dp,
        padH = 6.dp,
        fontSizeSp = 11,
      )
      StickerButton(
        text = "👀 $headLabel",
        pal = pal,
        onClick = onSelectKopf,
        bg = if (isKopf) pal.accent1 else pal.surface,
        fg = pal.ink,
        modifier = Modifier.weight(1f).testTag("mode_btn_kopf"),
        fillWidth = true,
        padV = 9.dp,
        padH = 6.dp,
        fontSizeSp = 11,
      )
      StickerButton(
        text = "🐾 $walkLabel",
        pal = pal,
        onClick = onRequestLaufen,
        bg = if (isLaufen) pal.mint else pal.surface,
        fg = pal.ink,
        modifier = Modifier.weight(1f).testTag("mode_btn_laufen"),
        fillWidth = true,
        padV = 9.dp,
        padH = 6.dp,
        fontSizeSp = 11,
      )
    }
    Text(
      text = explanation,
      fontSize = 12.sp,
      fontWeight = FontWeight.Bold,
      color = pal.subInk,
      modifier = Modifier.testTag("mode_explanation_text"),
    )
  }
}

@Composable
private fun VolumeOverlayDialog(
  state: MicroduckUiState,
  pal: DuckPalette,
  onSetVolume: (Int, Boolean) -> Unit,
  onToggleSpeech: () -> Unit,
  onToggleHandsFree: () -> Unit,
  onTestDuckSpeaker: () -> Unit,
  onOpenAudioSettings: () -> Unit,
  onDismiss: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(0.dp),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.58f))
        .clickable(onClick = onDismiss)
    )
    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .padding(20.dp)
        .fillMaxWidth()
        .widthIn(max = 420.dp)
        .testTag("volume_dialog")
        .background(pal.surface, shape)
        .border(3.dp, pal.ink, shape)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text("🔊 LAUTSTÄRKE & TON", fontWeight = FontWeight.Black, fontSize = 16.sp, color = pal.ink)
      val spkLbl = if (state.useDuckSpeaker) "🦆 Ente" else "📱 Handy"
      val micLbl = if (state.useDuckMic) "🦆 Ente" else "📱 Handy"
      Text(
        "Ausgabe: $spkLbl · Mikro: $micLbl",
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = pal.subInk,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        StickerButton(
          text = "−",
          pal = pal,
          onClick = { onSetVolume((state.duckVolumePct - 10).coerceIn(0, 100), true) },
          bg = pal.surface,
          fg = pal.ink,
          padV = 6.dp,
          padH = 12.dp,
          fontSizeSp = 15,
          modifier = Modifier.testTag("volume_minus_button"),
        )
        Text(
          "${state.duckVolumePct}%",
          fontWeight = FontWeight.Black,
          fontSize = 15.sp,
          color = pal.ink,
          modifier = Modifier.testTag("volume_value_text"),
        )
        Slider(
          value = state.duckVolumePct.toFloat(),
          onValueChange = { onSetVolume(it.toInt(), false) },
          onValueChangeFinished = { onSetVolume(state.duckVolumePct, true) },
          valueRange = 0f..100f,
          steps = 9,
          colors = SliderDefaults.colors(
            thumbColor = pal.accent2,
            activeTrackColor = pal.ink,
            inactiveTrackColor = Color(0xFFD8D2C5),
          ),
          modifier = Modifier.weight(1f),
        )
        StickerButton(
          text = "+",
          pal = pal,
          onClick = { onSetVolume((state.duckVolumePct + 10).coerceIn(0, 100), true) },
          bg = pal.accent4,
          fg = pal.ink,
          padV = 6.dp,
          padH = 12.dp,
          fontSizeSp = 15,
          modifier = Modifier.testTag("volume_plus_button"),
        )
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Stumm" to 0, "30%" to 30, "75%" to 75, "100%" to 100).forEach { (lbl, pct) ->
          val tag = when (pct) {
            0 -> "volume_preset_mute"
            75 -> "volume_preset_normal"
            else -> "volume_preset_$pct"
          }
          StickerButton(
            text = lbl,
            pal = pal,
            onClick = { onSetVolume(pct, true) },
            bg = if (state.duckVolumePct == pct) pal.primary else pal.surface,
            fg = if (state.duckVolumePct == pct) pal.primaryFg else pal.ink,
            modifier = Modifier.weight(1f).testTag(tag),
            fillWidth = true,
            padV = 7.dp,
            padH = 4.dp,
            fontSizeSp = 10,
          )
        }
      }
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StickerButton(
          text = if (state.speechEnabled) "Stimme: AN" else "Stimme: AUS",
          pal = pal,
          onClick = onToggleSpeech,
          bg = if (state.speechEnabled) pal.mint else pal.surface,
          fg = pal.ink,
          modifier = Modifier.weight(1f).testTag("volume_toggle_speech"),
          fillWidth = true,
          padV = 9.dp,
          fontSizeSp = 11,
        )
        StickerButton(
          text = if (state.handsFreeDialog) "Freihändig: AN" else "Freihändig: AUS",
          pal = pal,
          onClick = onToggleHandsFree,
          bg = if (state.handsFreeDialog) pal.accent1 else pal.surface,
          fg = pal.ink,
          modifier = Modifier.weight(1f).testTag("volume_toggle_handsfree"),
          fillWidth = true,
          padV = 9.dp,
          fontSizeSp = 11,
        )
      }
      StickerButton(
        text = "🔊 Ton testen",
        pal = pal,
        onClick = onTestDuckSpeaker,
        bg = pal.accent4,
        fg = pal.ink,
        fillWidth = true,
        padV = 9.dp,
        fontSizeSp = 11,
        modifier = Modifier.testTag("volume_test_duck_speaker_btn"),
      )
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StickerButton(
          text = "⚙ Audio-Menü",
          pal = pal,
          onClick = onOpenAudioSettings,
          bg = pal.surface,
          fg = pal.ink,
          modifier = Modifier.weight(1f),
          fillWidth = true,
          padV = 10.dp,
          fontSizeSp = 11,
        )
        StickerButton(
          text = "FERTIG",
          pal = pal,
          onClick = onDismiss,
          bg = pal.ink,
          fg = Color.White,
          modifier = Modifier.weight(1f).testTag("volume_close_button"),
          fillWidth = true,
          padV = 10.dp,
          fontSizeSp = 12,
        )
      }
    }
  }
}

@Composable
private fun WalkSafetyConfirmDialog(
  pal: DuckPalette,
  onAccept: () -> Unit,
  onCancel: () -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(0.dp),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .background(Color.Black.copy(alpha = 0.58f))
        .clickable(onClick = onCancel)
    )
    val shape = RoundedCornerShape(pal.radius)
    Column(
      modifier = Modifier
        .padding(20.dp)
        .fillMaxWidth()
        .widthIn(max = 420.dp)
        .testTag("walk_confirm_dialog")
        .background(pal.accent4, shape)
        .border(3.dp, pal.ink, shape)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text("🐾 LAUFEN FREIGEBEN?", fontWeight = FontWeight.Black, fontSize = 16.sp, color = pal.ink)
      Text(
        "Bitte prüfe kurz vor dem Aufstehen:\n1. Freie Bodenfläche ohne Stufen\n2. Ente unter deiner Aufsicht\n3. STOPP oder Gamepad griffbereit",
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = pal.ink,
      )
      StickerButton(
        text = "✓ FREIGEBEN & AUFSTEHEN",
        pal = pal,
        onClick = onAccept,
        bg = pal.mint,
        fg = pal.ink,
        padV = 13.dp,
        fontSizeSp = 12,
        fillWidth = true,
        modifier = Modifier.testTag("walk_confirm_accept"),
      )
      StickerButton(
        text = "ABBRECHEN",
        pal = pal,
        onClick = onCancel,
        bg = pal.surface,
        fg = pal.ink,
        padV = 10.dp,
        fontSizeSp = 12,
        fillWidth = true,
        modifier = Modifier.testTag("walk_confirm_cancel"),
      )
    }
  }
}

/**
 * Classic 1980s Atari CX40 Joystick + Glossy Red Arcade Fire Buttons!
 * Drag the stick smoothly in 360°; lifting your thumb immediately snaps back to center
 * and sends STOP (0, 0) for built-in deadman safety.
 */
@Composable
private fun AtariJoystickDeck(
  pal: DuckPalette,
  driveMode: Boolean,
  onToggleMode: (Boolean) -> Unit,
  onStickMove: (xNorm: Float, yNorm: Float) -> Unit,
  onStickRelease: () -> Unit,
  onRedButton: (String) -> Unit,
) {
  var knobOffset by remember { mutableStateOf(Offset.Zero) }
  var lastSendMs by remember { mutableStateOf(0L) }
  val curOnStickMove by rememberUpdatedState(onStickMove)
  val curOnStickRelease by rememberUpdatedState(onStickRelease)

  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      StickerButton(
        text = "👀 KOPF",
        pal = pal,
        onClick = { onToggleMode(false) },
        bg = if (!driveMode) pal.primary else pal.surface,
        fg = if (!driveMode) pal.primaryFg else pal.ink,
        modifier = Modifier.weight(1f).testTag("steuern_joystick_mode_head"),
        fillWidth = true,
        fontSizeSp = 12,
      )
      StickerButton(
        text = "🐾 FAHREN",
        pal = pal,
        onClick = { onToggleMode(true) },
        bg = if (driveMode) pal.accent2 else pal.surface,
        fg = if (driveMode) Color.White else pal.ink,
        modifier = Modifier.weight(1f).testTag("steuern_joystick_mode_drive"),
        fillWidth = true,
        fontSizeSp = 12,
      )
    }

    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.SpaceEvenly,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier = Modifier.size(182.dp).testTag("steuern_joystick_canvas"),
        contentAlignment = Alignment.Center,
      ) {
        Canvas(
          modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
              val maxR = size.width * 0.27f
              detectDragGestures(
                onDragEnd = {
                  knobOffset = Offset.Zero
                  curOnStickRelease()
                },
                onDragCancel = {
                  knobOffset = Offset.Zero
                  curOnStickRelease()
                },
                onDrag = { change, dragAmount ->
                  change.consume()
                  val cand = knobOffset + dragAmount
                  val dist = hypot(cand.x, cand.y)
                  knobOffset = if (dist > maxR && dist > 0f) {
                    Offset(cand.x / dist * maxR, cand.y / dist * maxR)
                  } else {
                    cand
                  }
                  val now = System.currentTimeMillis()
                  if (now - lastSendMs >= 80L) {
                    lastSendMs = now
                    val nx = (knobOffset.x / maxR).coerceIn(-1f, 1f)
                    val ny = (-knobOffset.y / maxR).coerceIn(-1f, 1f) // up = +1
                    curOnStickMove(nx, ny)
                  }
                },
              )
            }
        ) {
          val w = size.width
          val h = size.height
          val c = Offset(w / 2f, h / 2f)

          drawRoundRect(
            color = Color(0xFF1A1A22),
            topLeft = Offset(4f, 4f),
            size = Size(w - 8f, h - 8f),
            cornerRadius = CornerRadius(24f, 24f),
          )
          drawRoundRect(
            color = Color(0xFFFF7A2F),
            topLeft = Offset(14f, 14f),
            size = Size(w - 28f, h - 28f),
            cornerRadius = CornerRadius(18f, 18f),
            style = Stroke(width = 5f),
          )

          val arrowColor = Color(0xFFFFD23F)
          val up = Path().apply { moveTo(c.x, 22f); lineTo(c.x - 10f, 36f); lineTo(c.x + 10f, 36f); close() }
          val dn = Path().apply { moveTo(c.x, h - 22f); lineTo(c.x - 10f, h - 36f); lineTo(c.x + 10f, h - 36f); close() }
          val lt = Path().apply { moveTo(22f, c.y); lineTo(36f, c.y - 10f); lineTo(36f, c.y + 10f); close() }
          val rt = Path().apply { moveTo(w - 22f, c.y); lineTo(w - 36f, c.y - 10f); lineTo(w - 36f, c.y + 10f); close() }
          drawPath(up, arrowColor); drawPath(dn, arrowColor); drawPath(lt, arrowColor); drawPath(rt, arrowColor)

          drawCircle(Color(0xFF2B2B36), radius = w * 0.28f, center = c)
          drawCircle(Color(0xFF101016), radius = w * 0.22f, center = c, style = Stroke(width = 4f))
          drawCircle(Color(0xFF101016), radius = w * 0.14f, center = c, style = Stroke(width = 4f))

          val tip = Offset(c.x + knobOffset.x, c.y + knobOffset.y)
          drawLine(
            color = Color(0xFF0A0A0E),
            start = c,
            end = tip,
            strokeWidth = 22f,
            cap = StrokeCap.Round,
          )
          drawCircle(Color(0xFF14141A), radius = 34f, center = tip)
          drawCircle(Color(0xFF383846), radius = 34f, center = tip, style = Stroke(width = 4f))
          drawCircle(Color(0xFFE11D48), radius = 19f, center = tip)
          drawCircle(Color.White.copy(alpha = 0.55f), radius = 6f, center = Offset(tip.x - 6f, tip.y - 6f))
        }
      }

      Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          AtariRedFireButton("QUAK", pal, "steuern_fire_quak") { onRedButton("quack") }
          AtariRedFireButton("NICKEN", pal, "steuern_fire_nicken") { onRedButton("nod") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          AtariRedFireButton("SCHIEF", pal, "steuern_fire_schief") { onRedButton("head_tilt") }
          AtariRedFireButton("SITZ", pal, "steuern_fire_sitz") { onRedButton("sit") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          AtariRedFireButton("LICHT", pal, "steuern_fire_licht") { onRedButton("flashlight") }
          AtariRedFireButton("MITTE", pal, "steuern_fire_mitte") { onRedButton("center") }
        }
      }
    }
  }
}

@Composable
private fun AtariRedFireButton(label: String, pal: DuckPalette, tag: String, onClick: () -> Unit) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Box(modifier = Modifier.size(56.dp)) {
      Box(
        modifier = Modifier
          .size(52.dp)
          .offset(x = 3.dp, y = 3.dp)
          .background(pal.ink, CircleShape)
      )
      Box(
        modifier = Modifier
          .size(52.dp)
          .testTag(tag)
          .clip(CircleShape)
          .background(Color(0xFFE11D48), CircleShape)
          .border(2.5.dp, pal.ink, CircleShape)
          .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
      ) {
        Box(
          modifier = Modifier
            .align(Alignment.TopStart)
            .offset(x = 11.dp, y = 9.dp)
            .size(10.dp)
            .background(Color.White.copy(alpha = 0.45f), CircleShape)
        )
        Text("●", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
      }
    }
    Text(label, fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink, letterSpacing = 0.4.sp)
  }
}

@Composable
private fun HandDrawnDuckHero(mood: PetMood, isMemphis: Boolean, modifier: Modifier = Modifier, onTap: () -> Unit) {
  val tilt = when (mood) {
    PetMood.NEUGIERIG -> -9f
    PetMood.VERSPIELT -> 8f
    else -> 0f
  }
  Canvas(
    modifier = modifier
      .size(84.dp)
      .clickable(onClick = onTap)
  ) {
    val w = size.width
    val h = size.height
    val ink = Color(0xFF111116)
    rotate(tilt) {
      drawOval(Color(0xFFFFE14D), Offset(w * 0.14f, h * 0.18f), Size(w * 0.74f, h * 0.68f))
      drawOval(ink, Offset(w * 0.12f, h * 0.16f), Size(w * 0.74f, h * 0.68f), style = Stroke(width = 7f, cap = StrokeCap.Round))
      val tuft = Path().apply {
        moveTo(w * 0.44f, h * 0.17f)
        quadraticTo(w * 0.42f, h * 0.04f, w * 0.51f, h * 0.11f)
        quadraticTo(w * 0.57f, h * 0.04f, w * 0.58f, h * 0.17f)
      }
      drawPath(tuft, color = ink, style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
      drawCircle(ink, radius = w * 0.055f, center = Offset(w * 0.37f, h * 0.43f))
      drawCircle(Color.White, radius = w * 0.018f, center = Offset(w * 0.385f, h * 0.41f))
      drawCircle(ink, radius = w * 0.055f, center = Offset(w * 0.63f, h * 0.43f))
      drawCircle(Color.White, radius = w * 0.018f, center = Offset(w * 0.645f, h * 0.41f))
      drawOval(Color(0xFFE62E83).copy(alpha = 0.65f), Offset(w * 0.22f, h * 0.50f), Size(w * 0.10f, h * 0.055f))
      drawOval(Color(0xFFE62E83).copy(alpha = 0.65f), Offset(w * 0.68f, h * 0.50f), Size(w * 0.10f, h * 0.055f))
      drawOval(Color(0xFFFF7A2F), Offset(w * 0.29f, h * 0.52f), Size(w * 0.42f, h * 0.23f))
      drawOval(ink, Offset(w * 0.29f, h * 0.52f), Size(w * 0.42f, h * 0.23f), style = Stroke(width = 6f))
      val smile = Path().apply {
        moveTo(w * 0.38f, h * 0.63f)
        quadraticTo(w * 0.50f, h * 0.70f, w * 0.62f, h * 0.63f)
      }
      drawPath(smile, color = ink, style = Stroke(width = 5f, cap = StrokeCap.Round))
    }
    if (isMemphis) {
      drawCircle(Color(0xFF38E8F8), radius = 5f, center = Offset(w * 0.90f, h * 0.14f))
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MicroduckAppScaffold(
  state: MicroduckUiState,
  i18n: I18n,
  onSelectLanguage: (SupportedLanguage) -> Unit,
  sshInstaller: SshAudioBridgeInstaller?,
  credentialStore: KeystoreCredentialStore? = null,
  onToggleTheme: () -> Unit,
  onDiagnosticClick: () -> Unit,
  onStop: () -> Unit,
  onUtterance: (String) -> Unit,
  onDuFlexProbe: () -> Unit,
  onToggleSensor: (String) -> Unit,
  onSetLevel: (OperatingLevel, Boolean) -> Unit,
  onConfirmWalking: () -> Unit,
  onToggleHandover: () -> Unit,
  onProposeRoutine: (String, String) -> Unit,
  onDeleteRoutine: (String) -> Unit,
  onLearnObject: (String) -> Unit,
  onDeleteObject: (String) -> Unit,
  onTrainPersonPhotos: (String, Boolean, List<Uri>) -> Unit,
  onTestPersonPhoto: (Uri?) -> Unit,
  onDeletePerson: (String) -> Unit,
  onGameAction: (String) -> Unit,
  onSelectModel: (String) -> Unit,
  onAddCustomModel: (ProviderKind, String, String) -> Unit,
  onSaveApiKey: (String, String) -> Unit,
  onSafUri: (Uri?) -> Unit,
  onSelectCachedLiteRt: (String) -> Unit,
  onClearLiteRtCache: () -> Unit,
  onStartLocalModelDownload: (String, Boolean) -> Unit = { _, _ -> },
  onCancelLocalModelDownload: (String) -> Unit = {},
  onDeleteLocalModel: (String) -> Unit = {},
  onActivateLocalModel: (String) -> Unit = {},
  onRefreshLocalModels: () -> Unit = {},
  onTtsProbe: () -> Unit,
  onSelectDeVoice: (String) -> Unit,
  onPreviewDeVoice: () -> Unit,
  onSwitchTalkMode: (String) -> Unit,
  onToggleAudioRoute: (String) -> Unit,
  onReconnectDuckAudio: () -> Unit,
  onTestDuckSpeaker: () -> Unit = {},
  onSetVolume: (Int, Boolean) -> Unit,
  onTalkTrigger: (Boolean) -> Unit,
  onToggleHandsFree: () -> Unit,
  onBuiltinSkill: (String) -> Unit,
  onStopPlayModes: () -> Unit,
  onHeadSteer: (Float, Float) -> Unit,
  onDriveSteer: (Float, Float) -> Unit,
  onGemmaVisionPhoto: (Uri?) -> Unit,
  onSavePairing: (String, String, String) -> Unit,
  onConnectDuck: () -> Unit,
  onDisconnectDuck: () -> Unit,
  onReopenMedia: () -> Unit,
  onProbeLan: () -> Unit,
  onCompleteOnboarding: () -> Unit,
  onReopenOnboarding: () -> Unit,
  onScanLan: () -> Unit,
  onSelectDiscoveredDuck: (DiscoveredDuck) -> Unit,
  onQrCodeScanned: (ParsedSetupCode) -> Unit,
  onRunPortDiagnostics: () -> Unit,
  onAudioBridgeStatusChanged: (Boolean) -> Unit,
  onSaveProviderConfig: (ProviderConfig) -> Unit,
  onSaveProviderApiKey: (ProviderKind, String) -> Unit,
  onTestProvider: (ProviderKind) -> Unit,
  onSelectVoiceChatModel: (ModelSelectionRef, Boolean) -> Unit,
  onSelectVisionModel: (ModelSelectionRef) -> Unit,
  onSetLiveVisionBridge: (LiveVisionBridgeMode) -> Unit,
  webRtcController: DuckWebRtcController,
  onWebRtcPhase: (String, String) -> Unit,
  onWebRtcControlLine: (String) -> Unit,
  onLiveCameraFrame: (ByteArray, String) -> Unit,
  onExportSync: (String) -> String,
  onImportSync: (String, String) -> Unit,
  onMarkOfflineCard: (String, String) -> Unit,
  onToggleExpertSettings: () -> Unit,
  onRefreshCapabilities: () -> Unit,
  onApplyRobotSetting: (String, String, Boolean) -> Unit,
  onResetRobotSetting: (String) -> Unit,
  onSwitchDuck: (String) -> Unit,
  onDeleteDuck: (String) -> Unit,
  buildRobotctlCommand: (String, String) -> String,
  onSelectAttentionMode: (AttentionMode, Boolean) -> Unit,
  onUpdateFaceGazeConfig: (FaceGazeConfig) -> Unit,
  onResetFaceGazeNeutral: () -> Unit,
  onRefreshSkillCatalog: (String) -> Unit,
  onToggleCommunityOptIn: (Boolean) -> Unit,
  onInstallHubSkill: (SkillCatalogItem, Double?, List<Double>?) -> Unit,
  onUninstallSkill: (String) -> Unit,
  onExecuteSkill: (InstalledSkillRecord, List<Double>?) -> Unit,
  onToggleFavoriteSkill: (String) -> Unit,
  onImportLocalOnnxUri: (Uri?) -> Unit,
  onImportFromHfRepo: (String) -> Unit,
  onSaveSequence: (CustomTrickSequence) -> Unit,
  onDeleteSequence: (String) -> Unit,
  onRunSequence: (CustomTrickSequence) -> Unit,
  onStopSequence: () -> Unit,
  onSelectDpadMode: (ControllerDpadMode) -> Unit,
  onBindPadButton: (String, String) -> Unit,
  onResetPadButton: (String) -> Unit,
  onResetAllPadButtons: () -> Unit,
  onRefreshPadBindings: () -> Unit,
  onApplyControllerProfile: (ControllerProfile) -> Unit,
  onCreateControllerProfile: (String) -> Unit,
  onDeleteControllerProfile: (String) -> Unit,
  onTriggerCoordinatedGrab: () -> Unit,
  onTriggerOpenBeak: () -> Unit,
  onTogglePocketMode: () -> Unit = {},
  onSetAutoReconnect: (Boolean) -> Unit = {},
  onCancelAutoReconnect: () -> Unit = {},
  onToggleProactivePet: (Boolean) -> Unit = {},
  onRunProactivePetTickNow: () -> Unit = {},
  onAddEpisodicMemory: (String, String, String) -> Unit = { _, _, _ -> },
  onDeleteEpisodicMemory: (String) -> Unit = {},
  onLearnVisualObjectFromPhoto: (String, Uri?) -> Unit = { _, _ -> },
  onRecognizeVisualObjectFromPhoto: (Uri?) -> Unit = {},
  onSaveUnifiedTrick: (CustomTrickSequence, String, String?) -> Unit = { _, _, _ -> },
  onStartSpeechPlay: (SpeechPlayActivity) -> Unit = {},
  onNextSpeechPlayPrompt: () -> Unit = {},
  onPraiseSpeechPlay: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val pal = if (state.uiTheme == "sketchbook") SketchbookPalette else MemphisPalette
  val lang = state.language
  var selectedTab by rememberSaveable { mutableIntStateOf(0) }
  var steuernSubTab by rememberSaveable { mutableIntStateOf(0) } // 0=Joystick, 1=Aufmerksamkeit, 2=Controller & Hilfe
  var settingsOpen by rememberSaveable { mutableStateOf(false) }
  var openAccordion by rememberSaveable { mutableStateOf(if (!state.hasSetupCode) "pairing" else "") }
  var helpCenterOpen by rememberSaveable { mutableStateOf(false) }
  var volumeOverlayOpen by rememberSaveable { mutableStateOf(false) }
  var walkConfirmOpen by rememberSaveable { mutableStateOf(false) }
  var qrScannerOpen by rememberSaveable { mutableStateOf(false) }
  var audioWizardOpen by rememberSaveable { mutableStateOf(false) }
  var hoistedSkillDetailItem by remember { mutableStateOf<SkillCatalogItem?>(null) }
  var hoistedSettingInfoEntry by remember { mutableStateOf<RobotSettingEntry?>(null) }
  var hoistedSettingSafetyConfirm by remember { mutableStateOf<Pair<RobotSettingEntry, String>?>(null) }
  var selectedProviderCode by rememberSaveable { mutableStateOf(ProviderKind.LOCAL.code) }
  var pendingAfterWalkConfirm by remember { mutableStateOf<(() -> Unit)?>(null) }
  var moodExpanded by rememberSaveable { mutableStateOf(false) }
  var joystickDriveMode by rememberSaveable { mutableStateOf(false) }
  var missingStarted by rememberSaveable { mutableStateOf(false) }
  var personName by rememberSaveable { mutableStateOf("") }
  var personConsent by rememberSaveable { mutableStateOf(false) }
  var objLabel by rememberSaveable { mutableStateOf("Mein Lieblingshäferl") }
  var episodeNoteInput by rememberSaveable { mutableStateOf("") }
  val selectedTrickActions = remember { mutableStateListOf("head_tilt", "nod") }

  val mainScrollState = rememberScrollState()
  LaunchedEffect(selectedTab, settingsOpen, helpCenterOpen) {
    mainScrollState.scrollTo(0)
  }

  val openSettingsSection: (String) -> Unit = { sec ->
    openAccordion = sec
    settingsOpen = true
  }

  // Dual-Edition walking gate: 1-tap in personal local edition (DEFAULT_WALK_MODE=true),
  // explicit confirmation overlay in public OSS edition (DEFAULT_WALK_MODE=false)
  val requestWalkingOrRun: (() -> Unit) -> Unit = { action ->
    if (state.operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) {
      if (BuildConfig.DEFAULT_WALK_MODE) {
        onConfirmWalking()
        action()
      } else {
        pendingAfterWalkConfirm = action
        walkConfirmOpen = true
      }
    } else {
      action()
    }
  }

  val hasOpenOverlay = helpCenterOpen ||
    hoistedSkillDetailItem != null ||
    hoistedSettingInfoEntry != null ||
    hoistedSettingSafetyConfirm != null ||
    qrScannerOpen ||
    audioWizardOpen ||
    volumeOverlayOpen ||
    walkConfirmOpen ||
    !state.onboardingCompleted ||
    settingsOpen

  BackHandler(enabled = hasOpenOverlay) {
    when {
      helpCenterOpen -> helpCenterOpen = false
      hoistedSkillDetailItem != null -> hoistedSkillDetailItem = null
      hoistedSettingInfoEntry != null -> hoistedSettingInfoEntry = null
      hoistedSettingSafetyConfirm != null -> hoistedSettingSafetyConfirm = null
      qrScannerOpen -> qrScannerOpen = false
      audioWizardOpen -> audioWizardOpen = false
      volumeOverlayOpen -> volumeOverlayOpen = false
      walkConfirmOpen -> {
        walkConfirmOpen = false
        pendingAfterWalkConfirm = null
      }
      !state.onboardingCompleted -> onCompleteOnboarding()
      settingsOpen -> settingsOpen = false
    }
  }

  val context = LocalContext.current
  val safPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      try {
        context.contentResolver.takePersistableUriPermission(uri, AndroidIntent.FLAG_GRANT_READ_URI_PERMISSION)
      } catch (_: Exception) {
      }
      onSafUri(uri)
    }
  }
  val onnxSkillPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) {
      onImportLocalOnnxUri(uri)
    }
  }
  val trainPhotosPicker = rememberLauncherForActivityResult(
    ActivityResultContracts.PickMultipleVisualMedia(maxItems = 5),
  ) { uris ->
    if (uris.isNotEmpty()) onTrainPersonPhotos(personName, personConsent, uris)
  }
  val testPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) onTestPersonPhoto(uri)
  }
  val visionPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) onGemmaVisionPhoto(uri)
  }
  val visualObjLearnPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) onLearnVisualObjectFromPhoto(objLabel, uri)
  }
  val visualObjRecognizePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
    if (uri != null) onRecognizeVisualObjectFromPhoto(uri)
  }
  val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    onTalkTrigger(granted)
  }
  val triggerSmartTalk: () -> Unit = {
    val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    if (hasPerm) onTalkTrigger(true) else micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
  }
  val localNetPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
    onConnectDuck()
  }
  val requestConnectWithLocalNet: () -> Unit = {
    val perm = "android.permission.ACCESS_LOCAL_NETWORK"
    if (Build.VERSION.SDK_INT >= 37 &&
      ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
    ) {
      localNetPermLauncher.launch(perm)
    } else {
      onConnectDuck()
    }
  }

  val statusText = if (state.diagnosticClicks == 0) {
    "Status: Bereit (Diagnose, Motoren in Ruhe)"
  } else {
    "Status: Lokal geprüft (Klick #${state.diagnosticClicks})"
  }

  val cbColors = CheckboxDefaults.colors(
    checkedColor = pal.ink,
    uncheckedColor = pal.ink,
    checkmarkColor = Color.White,
  )

  Box(modifier = modifier.fillMaxSize()) {
  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = pal.bg,
    topBar = {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .background(pal.surface)
          .statusBarsPadding()
          .displayCutoutPadding()
          .border(width = 2.5.dp, color = pal.ink),
        contentAlignment = Alignment.Center,
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 680.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
              text = "MICRODUCK",
              fontWeight = FontWeight.Black,
              fontSize = 18.sp,
              color = pal.ink,
              letterSpacing = 0.8.sp,
              maxLines = 1,
            )
            Box(
              modifier = Modifier
                .background(pal.accent4, RoundedCornerShape(99.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(99.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
              Text("${state.batteryPct}%", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink)
            }
          }
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            StickerButton(
              text = i18n.tFor(lang, "nav.stop"),
              pal = pal,
              onClick = onStop,
              bg = pal.stop,
              fg = Color.White,
              padV = 7.dp,
              padH = 12.dp,
              fontSizeSp = 12,
              modifier = Modifier.testTag("stop_button"),
            )
            StickerButton(
              text = "?",
              pal = pal,
              onClick = { helpCenterOpen = true },
              bg = if (helpCenterOpen) pal.accent1 else pal.accent4,
              fg = pal.ink,
              padV = 7.dp,
              padH = 10.dp,
              fontSizeSp = 13,
              modifier = Modifier.testTag("help_button"),
            )
            StickerButton(
              text = if (settingsOpen) "✕" else "⚙",
              pal = pal,
              onClick = { settingsOpen = !settingsOpen },
              bg = if (settingsOpen) pal.accent2 else pal.surface,
              fg = if (settingsOpen) Color.White else pal.ink,
              padV = 7.dp,
              padH = 11.dp,
              fontSizeSp = 13,
              modifier = Modifier.testTag("settings_button"),
            )
          }
        }
      }
    },
    bottomBar = {
      if (!settingsOpen && !helpCenterOpen) {
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .background(pal.surface)
            .border(width = 2.5.dp, color = pal.ink)
            .navigationBarsPadding(),
          contentAlignment = Alignment.Center,
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .widthIn(max = 680.dp)
              .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            val tabs = listOf(
              (if (lang == SupportedLanguage.DE) "ENTE" else i18n.tFor(lang, "nav.tab_duck")) to "tab_ente",
              (if (lang == SupportedLanguage.DE) "STEUERN" else i18n.tFor(lang, "nav.tab_control")) to "tab_steuern",
              i18n.tFor(lang, "nav.tab_skills") to "tab_skills",
              i18n.tFor(lang, "nav.tab_play") to "tab_spielen",
              (if (lang == SupportedLanguage.DE) "MERKEN" else i18n.tFor(lang, "nav.tab_memory")) to "tab_merken",
            )
            tabs.forEachIndexed { idx, (label, tag) ->
              StickerButton(
                text = label,
                pal = pal,
                onClick = { selectedTab = idx },
                bg = if (selectedTab == idx) pal.primary else pal.surface,
                fg = if (selectedTab == idx) pal.primaryFg else pal.ink,
                modifier = Modifier.weight(1f).testTag(tag),
                fillWidth = true,
                padV = 10.dp,
                padH = 2.dp,
                fontSizeSp = 10,
              )
            }
          }
        }
      }
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .imePadding(),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = 680.dp)
          .verticalScroll(mainScrollState)
          .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // Single slim connection bar (never stacked with a second cloud bar!)
        if (state.liveDuckConnected) {
          Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("connection_banner")
                .background(pal.mint, RoundedCornerShape(9.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              val tempStr = state.motorTempC?.let { " · ${it.toInt()}°C" } ?: ""
              val audioTag = if (state.duckAudioConnected) " · 🎙9446" else ""
              Text(
                "● LIVE · ${state.robotName.uppercase()}$tempStr$audioTag",
                fontSize = 12.sp,
                fontWeight = FontWeight.Black,
                color = pal.ink,
                modifier = Modifier.weight(1f),
              )
              StickerButton(
                text = "TRENNEN",
                pal = pal,
                onClick = onDisconnectDuck,
                bg = pal.surface,
                fg = pal.ink,
                padV = 4.dp,
                padH = 9.dp,
                fontSizeSp = 10,
                modifier = Modifier.testTag("connection_action_button"),
              )
            }
            if ((state.useDuckSpeaker || state.useDuckMic) && !state.duckAudioConnected) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .background(pal.accent4, RoundedCornerShape(9.dp))
                  .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
                  .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  "⚠ Enten-Ton (9446) aus – Handy-Ton aktiv",
                  fontSize = 11.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.ink,
                  modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  StickerButton(
                    text = "↻ PRÜFEN",
                    pal = pal,
                    onClick = onReconnectDuckAudio,
                    bg = pal.surface,
                    fg = pal.ink,
                    padV = 4.dp,
                    padH = 7.dp,
                    fontSizeSp = 10,
                  )
                  StickerButton(
                    text = "🎙 STARTEN",
                    pal = pal,
                    onClick = { audioWizardOpen = true },
                    bg = pal.accent1,
                    fg = pal.ink,
                    padV = 4.dp,
                    padH = 7.dp,
                    fontSizeSp = 10,
                  )
                }
              }
            }
          }
        } else {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("connection_banner")
              .background(pal.accent4, RoundedCornerShape(9.dp))
              .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
              .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "${i18n.tFor(lang, "common.simulated").uppercase()} · ${state.robotName.ifBlank { "Microduck" }}${if (state.robotIp.isNotBlank()) " (${state.robotIp})" else ""}",
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
              color = pal.ink,
              modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
              StickerButton(
                text = "❓ ${i18n.tFor(lang, "common.help")}",
                pal = pal,
                onClick = { helpCenterOpen = true },
                bg = pal.surface,
                fg = pal.ink,
                padV = 4.dp,
                padH = 7.dp,
                fontSizeSp = 10,
                modifier = Modifier.testTag("banner_help_button"),
              )
              StickerButton(
                text = if (state.hasSetupCode) i18n.tFor(lang, "duck_home.connect_duck") else "KOPPELN",
                pal = pal,
                onClick = {
                  if (state.hasSetupCode) requestConnectWithLocalNet() else openSettingsSection("pairing")
                },
                bg = pal.accent1,
                fg = pal.ink,
                padV = 4.dp,
                padH = 9.dp,
                fontSizeSp = 10,
                modifier = Modifier.testTag("connection_action_button"),
              )
            }
          }
        }

        // v4.0 Subtle Reconnect Status Pill (only visible during active exponential auto-reconnect)
        if (state.connectionSupervisor.phase == ConnectionPhase.RECONNECTING) {
          val delaySec = ((state.connectionSupervisor.nextRetryDelayMs + 500L) / 1000L).coerceAtLeast(1L)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("reconnect_banner")
              .background(pal.accent1.copy(alpha = 0.25f), RoundedCornerShape(9.dp))
              .border(2.dp, pal.ink, RoundedCornerShape(9.dp))
              .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              "🔄 Verbinde neu (Versuch #${state.connectionSupervisor.attempt}, in ${delaySec}s) · Keine Bewegungs-Wiederholung",
              fontSize = 11.sp,
              fontWeight = FontWeight.Bold,
              color = pal.ink,
              modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            StickerButton(
              text = "ABBRECHEN",
              pal = pal,
              onClick = onCancelAutoReconnect,
              bg = pal.surface,
              fg = pal.ink,
              padV = 4.dp,
              padH = 8.dp,
              fontSizeSp = 10,
              modifier = Modifier.testTag("reconnect_cancel_button"),
            )
          }
        }

        // Persistent WebRTC Live Camera + control DataChannel host
        val persistentWsUrl = state.mediaWsUrl
        if (persistentWsUrl != null) {
          val camHeight = when {
            settingsOpen || helpCenterOpen -> 2.dp
            selectedTab == 1 -> 210.dp
            selectedTab == 0 -> 116.dp
            else -> 2.dp
          }
          val visibleFrame = camHeight > 10.dp
          Box(
            modifier = if (visibleFrame) {
              Modifier
                .fillMaxWidth()
                .height(camHeight)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF111116), RoundedCornerShape(10.dp))
                .border(2.5.dp, pal.ink, RoundedCornerShape(10.dp))
            } else {
              Modifier.size(2.dp)
            },
          ) {
            DuckLiveCameraWebView(
              wsUrl = persistentWsUrl,
              controller = webRtcController,
              onPhase = onWebRtcPhase,
              onControlLine = onWebRtcControlLine,
              onFrameCaptured = onLiveCameraFrame,
              modifier = Modifier.fillMaxSize(),
            )
            if (visibleFrame && state.attentionMode != AttentionMode.OFF) {
              TrackingCameraOverlayHud(overlayState = state.trackingOverlay)
            }
          }
        }

        if (helpCenterOpen) {
          // ══════════════════════════════════════════════════════════════════
          // ❓ HILFE- & FEHLERBEHEBUNGS-ZENTRUM (100 % Offline, 5 Sprachen, STOPP immer sichtbar!)
          // ══════════════════════════════════════════════════════════════════
          HelpCenterOverlay(
            uiTheme = state.uiTheme,
            i18n = i18n,
            language = lang,
            onStartTutorial = {
              helpCenterOpen = false
              settingsOpen = false
              onReopenOnboarding()
            },
            onQuickAction = { actionId ->
              helpCenterOpen = false
              when (actionId) {
                "pairing" -> openSettingsSection("pairing")
                "scan_lan" -> {
                  openSettingsSection("pairing")
                  onScanLan()
                }
                "open_qr" -> qrScannerOpen = true
                "audio" -> openSettingsSection("audio")
                "open_audio_wizard" -> audioWizardOpen = true
                "safety" -> openSettingsSection("safety")
                "enable_walk" -> {
                  settingsOpen = false
                  selectedTab = 0
                  requestWalkingOrRun {}
                }
                "ai", "open_ai" -> openSettingsSection("ai")
                "attention" -> {
                  settingsOpen = false
                  selectedTab = 1
                  steuernSubTab = 1
                }
                "skills" -> {
                  settingsOpen = false
                  selectedTab = 2
                }
                "controller", "open_controller" -> {
                  settingsOpen = false
                  selectedTab = 1
                  steuernSubTab = 2
                }
                "backup" -> openSettingsSection("backup")
                "reconnect_camera" -> {
                  settingsOpen = false
                  selectedTab = 1
                  onReopenMedia()
                }
                else -> openSettingsSection("diag")
              }
            },
            onDismiss = { helpCenterOpen = false },
          )
        } else if (settingsOpen) {
          // ══════════════════════════════════════════════════════════════════
          // ⚙ EINSTELLUNGEN — 7 Collapsible Accordions with Live Subtitles
          // ══════════════════════════════════════════════════════════════════
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text("⚙ ${i18n.tFor(lang, "settings.title").uppercase()}", fontWeight = FontWeight.Black, fontSize = 17.sp, color = pal.ink)
            StickerButton(
              text = i18n.tFor(lang, "common.done"),
              pal = pal,
              onClick = { settingsOpen = false },
              bg = pal.primary,
              fg = pal.primaryFg,
              padV = 6.dp,
              padH = 12.dp,
              fontSizeSp = 11,
            )
          }

          // 0. ROBOTER-EINSTELLUNGEN & MEHRERE ENTEN (v3.0 Capability Discovery, 8 Bereiche, Kontext-Hilfe)
          CollapsibleAccordionCard(
            title = "0 · 🦆 ${i18n.tFor(lang, "settings.acc_robot")}",
            summary = "Firmware ${state.capabilities.firmwareVersion} · ${state.savedDucks.size.coerceAtLeast(1)} Ente(n) · ${state.robotSettings.size} Parameter",
            expanded = openAccordion == "robot_settings",
            onToggle = { openAccordion = if (openAccordion == "robot_settings") "" else "robot_settings" },
            pal = pal,
            headerTag = "acc_robot_settings_header",
            contentTag = "acc_robot_settings_content",
          ) {
            RobotSettingsInspectorPanel(
              uiTheme = state.uiTheme,
              capabilities = state.capabilities,
              entries = state.robotSettings,
              savedDucks = state.savedDucks,
              activeDuckId = state.activeDuckId,
              expertMode = state.expertSettingsMode,
              onToggleExpertMode = onToggleExpertSettings,
              onRefreshCapabilities = onRefreshCapabilities,
              onApplySetting = onApplyRobotSetting,
              onResetSetting = onResetRobotSetting,
              onSwitchDuck = onSwitchDuck,
              onDeleteDuck = onDeleteDuck,
              buildRobotctlCommand = buildRobotctlCommand,
              onOpenInfoEntry = { hoistedSettingInfoEntry = it },
              onOpenSafetyConfirm = { entry, pendingVal -> hoistedSettingSafetyConfirm = entry to pendingVal },
            )
          }

          // 1. VERBINDUNG & EINRICHTUNG (v2.0 Connection Center: Auto-Discovery, QR Scanner, 3-Port Dashboard, 1-Click SSH Wizard)
          var rName by remember(state.robotName) { mutableStateOf(state.robotName) }
          var rIp by remember(state.robotIp) { mutableStateOf(state.robotIp) }
          var sCode by remember { mutableStateOf("") }
          val pairingSummary = if (state.liveDuckConnected) {
            "Live · ${state.robotName} (${state.robotIp})"
          } else if (state.hasSetupCode) {
            "Gekoppelt (${state.setupCodeRobotId}) · ${state.robotIp.ifBlank { "IP fehlt" }}"
          } else {
            "Noch nicht gekoppelt · WLAN-Suche oder QR scannen"
          }
          CollapsibleAccordionCard(
            title = "1 · 🔌 ${i18n.tFor(lang, "settings.acc_pairing")}",
            summary = pairingSummary,
            expanded = openAccordion == "pairing",
            onToggle = { openAccordion = if (openAccordion == "pairing") "" else "pairing" },
            pal = pal,
            headerTag = "acc_pairing_header",
            contentTag = "acc_pairing_content",
            bgColor = if (state.liveDuckConnected) Color(0xFFE7FFF5) else pal.surface,
          ) {
            Text(state.liveDuckStatus, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.subInk)
            if (state.setupCodeRobotId.isNotEmpty()) {
              Text("Roboter-ID: ${state.setupCodeRobotId} (sicher im Keystore gespeichert)", fontSize = 12.sp, color = pal.subInk)
            }

            // Guided Auto-Discovery & Offline QR Scanner
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = if (state.isScanningLan) "⏳ SUCHE…" else "🔍 WLAN SUCHEN",
                pal = pal,
                onClick = onScanLan,
                bg = pal.accent1,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("conn_discover_btn"),
                fillWidth = true,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "📷 QR SCANNEN",
                pal = pal,
                onClick = { qrScannerOpen = true },
                bg = pal.primary,
                fg = pal.primaryFg,
                modifier = Modifier.weight(1f).testTag("conn_qr_scan_btn"),
                fillWidth = true,
                fontSizeSp = 11,
              )
            }

            if (state.discoveredDucks.isNotEmpty()) {
              Text("GEFUNDENE ENTEN IM WLAN:", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.subInk)
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.discoveredDucks.forEach { duck ->
                  val sel = duck.ip == state.robotIp
                  HighContrastChip(
                    selected = sel,
                    label = "🦆 ${duck.name} · ${duck.ip} (${duck.source})",
                    pal = pal,
                  ) {
                    rName = duck.name
                    rIp = duck.ip
                    onSelectDiscoveredDuck(duck)
                  }
                }
              }
            }

            // Live 3-Port Dashboard + Plain-German Diagnostics
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              @Composable
              fun PortPill(label: String, open: Boolean?, mod: Modifier) {
                val bg = when (open) {
                  true -> pal.mint
                  false -> Color(0xFFFFD6DC)
                  null -> Color(0xFFEDE8DC)
                }
                val icon = when (open) {
                  true -> "●"
                  false -> "✕"
                  null -> "○"
                }
                Box(
                  modifier = mod
                    .background(bg, RoundedCornerShape(8.dp))
                    .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                  contentAlignment = Alignment.Center,
                ) {
                  Text("$icon $label", fontSize = 10.sp, fontWeight = FontWeight.Black, color = pal.ink, maxLines = 1)
                }
              }
              PortPill("9444 Steuer", state.wifiLaneReachable, Modifier.weight(1f))
              PortPill("9443 Kamera", state.gatewayReachable, Modifier.weight(1f))
              PortPill("9446 Audio", state.audioBridgeReachable, Modifier.weight(1f))
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = "🩺 DIAGNOSE",
                pal = pal,
                onClick = {
                  onSavePairing(rName, rIp, sCode)
                  if (sCode.isNotBlank()) sCode = ""
                  onRunPortDiagnostics()
                },
                bg = pal.accent4,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("conn_diag_btn"),
                fillWidth = true,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "🎙 AUDIO-ASSISTENT",
                pal = pal,
                onClick = {
                  if (rIp.isNotBlank() && rIp != state.robotIp) {
                    onSavePairing(rName, rIp, sCode)
                    sCode = ""
                  }
                  audioWizardOpen = true
                },
                bg = if (state.audioBridgeReachable == true) pal.mint else pal.accent3,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("audio_wizard_open_btn"),
                fillWidth = true,
                fontSizeSp = 11,
              )
            }

            state.portDiagnostics?.let { diag ->
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                  .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                  .padding(10.dp),
              ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                  Text(diag.hintDe, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = pal.ink)
                  Text("Tipp: ${diag.actionHint}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
                }
              }
            }

            Text("MANUELLE KOPPLUNG:", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            HighContrastField(value = rName, onValueChange = { rName = it }, label = "Name (z. B. My Microduck)", pal = pal, modifier = Modifier.fillMaxWidth())
            HighContrastField(value = rIp, onValueChange = { rIp = it }, label = "WLAN-IP (z. B. microduck.local)", pal = pal, modifier = Modifier.fillMaxWidth())
            HighContrastField(
              value = sCode,
              onValueChange = { sCode = it },
              label = "QR-Code md1:... (${if (state.hasSetupCode) "gesichert – leer lassen zum Behalten" else "einfügen"})",
              pal = pal,
              isPassword = true,
              modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = "📋 EINFÜGEN",
                pal = pal,
                onClick = {
                  val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                  val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                  if (clip.isNotEmpty()) sCode = clip
                },
                bg = pal.accent4,
                fg = pal.ink,
                modifier = Modifier.weight(1f),
                fillWidth = true,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "LAN PRÜFEN",
                pal = pal,
                onClick = {
                  onSavePairing(rName, rIp, sCode)
                  if (sCode.isNotBlank()) sCode = ""
                  onProbeLan()
                },
                bg = pal.accent1,
                fg = pal.ink,
                modifier = Modifier.weight(1f),
                fillWidth = true,
                fontSizeSp = 11,
              )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = if (state.liveDuckConnected) "NEU VERBINDEN" else "SPEICHERN & VERBINDEN",
                pal = pal,
                onClick = {
                  onSavePairing(rName, rIp, sCode)
                  sCode = ""
                  requestConnectWithLocalNet()
                },
                bg = pal.primary,
                fg = pal.primaryFg,
                modifier = Modifier.weight(1f),
                fillWidth = true,
                fontSizeSp = 11,
              )
              if (state.liveDuckConnected) {
                StickerButton(text = "TRENNEN", pal = pal, onClick = onDisconnectDuck, bg = pal.stop, fg = Color.White, padH = 12.dp, fontSizeSp = 11)
              }
            }

            // v4.0 Auto-Reconnect Toggle (ConnectionSupervisor, zero motion replay)
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                  i18n.tFor(lang, "reconnect.auto_reconnect_label"),
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.ink,
                )
                Text(
                  i18n.tFor(lang, "reconnect.no_motion_replay_note"),
                  fontSize = 10.sp,
                  color = pal.subInk,
                )
              }
              Spacer(Modifier.width(8.dp))
              HighContrastChip(
                selected = state.connectionSupervisor.autoReconnectEnabled,
                label = if (state.connectionSupervisor.autoReconnectEnabled) "AN" else "AUS",
                pal = pal,
                modifier = Modifier.testTag("settings_auto_reconnect_toggle"),
              ) {
                onSetAutoReconnect(!state.connectionSupervisor.autoReconnectEnabled)
              }
            }
          }

          // 2. KI-MODELL & CLOUD (v2.0 8-Provider Hub + Live Test/Fetch + Split Audio vs. Vision Slots!)
          val activeAudioSlotLabel = if (state.routing.useRealtimeVoiceWhenAvailable && state.routing.voiceLiveModel != null) {
            "${providerShortLabel(state.routing.voiceLiveModel.provider)} · ${state.routing.voiceLiveModel.modelId}"
          } else {
            "${providerShortLabel(state.routing.chatModel.provider)} · ${state.routing.chatModel.modelId}"
          }
          val activeVisionSlotLabel = "${providerShortLabel(state.routing.visionModel.provider)} · ${state.routing.visionModel.modelId}"
          val aiSummary = "🎙 $activeAudioSlotLabel · 👁 $activeVisionSlotLabel"
          CollapsibleAccordionCard(
            title = "2 · 🧠 ${i18n.tFor(lang, "settings.acc_ai")}",
            summary = aiSummary,
            expanded = openAccordion == "ai",
            onToggle = { openAccordion = if (openAccordion == "ai") "" else "ai" },
            pal = pal,
            headerTag = "acc_ai_header",
            contentTag = "acc_ai_content",
          ) {
            Text("Schnellwahl für das Sprachgespräch:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
            val isGem = state.allowCloud && state.liveProvider == LiveProvider.GEMINI_LIVE
            val isOai = state.allowCloud && state.liveProvider == LiveProvider.OPENAI_REALTIME
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              StickerButton(
                text = "LOKAL",
                pal = pal,
                onClick = { onSwitchTalkMode("local") },
                bg = if (!state.allowCloud) pal.primary else pal.surface,
                fg = if (!state.allowCloud) pal.primaryFg else pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_ai_local"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "GEMINI LIVE",
                pal = pal,
                onClick = { onSwitchTalkMode("gemini") },
                bg = if (isGem) pal.accent2 else pal.surface,
                fg = if (isGem) Color.White else pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_ai_gemini"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "OPENAI LIVE",
                pal = pal,
                onClick = { onSwitchTalkMode("openai") },
                bg = if (isOai) pal.accent3 else pal.surface,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_ai_openai"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(
                checked = state.allowCloud,
                onCheckedChange = { onToggleSensor("cloud") },
                colors = cbColors,
                modifier = Modifier.testTag("settings_cloud_checkbox"),
              )
              Text("Cloud-Anbieter erlauben (Opt-In · Offline-Standard)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pal.ink)
            }

            // ── 8-PROVIDER HUB ─────────────────────────────────────────────
            val activeProv = ProviderKind.fromCode(selectedProviderCode) ?: ProviderKind.LOCAL
            val activeCfg = state.providerConfigs[activeProv] ?: ProviderConfig(provider = activeProv)
            val activeKeyMasked = state.apiKeysMasked[activeProv].orEmpty()
            val activeTestRes = state.connectionResults[activeProv]

            Text("ANBIETER KONFIGURIEREN (8 ANBIETER):", fontSize = 12.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              ProviderKind.entries.forEach { pk ->
                val hasKey = state.apiKeysMasked[pk]?.isNotBlank() == true
                val okBadge = when {
                  state.connectionResults[pk]?.ok == true -> " ✓"
                  hasKey -> " 🔑"
                  else -> ""
                }
                HighContrastChip(
                  selected = activeProv == pk,
                  label = "${providerShortLabel(pk)}$okBadge",
                  pal = pal,
                  modifier = Modifier.testTag("provider_chip_${pk.code}"),
                ) {
                  selectedProviderCode = pk.code
                }
              }
            }

            Box(
              modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFFFDFBF7), RoundedCornerShape(10.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(10.dp))
                .padding(10.dp),
            ) {
              Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(activeProv.labelDe, fontSize = 13.sp, fontWeight = FontWeight.Black, color = pal.ink)

                if (activeProv == ProviderKind.LOCAL_LAN) {
                  var lanUrl by remember(activeProv, activeCfg.baseUrl) { mutableStateOf(activeCfg.baseUrl) }
                  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                      LocalServerFlavor.OLLAMA to "http://192.168.1.100:11434/v1",
                      LocalServerFlavor.LM_STUDIO to "http://192.168.1.100:1234/v1",
                      LocalServerFlavor.LLAMA_CPP to "http://192.168.1.100:8080/v1",
                      LocalServerFlavor.VLLM to "http://192.168.1.100:8000/v1",
                    ).forEach { (flav, sampleUrl) ->
                      HighContrastChip(
                        selected = activeCfg.localFlavor == flav,
                        label = flav.labelDe,
                        pal = pal,
                      ) {
                        val nextUrl = if (lanUrl.isBlank() || lanUrl.contains("192.168.1.100")) sampleUrl else lanUrl
                        lanUrl = nextUrl
                        onSaveProviderConfig(activeCfg.copy(baseUrl = nextUrl, localFlavor = flav, enabled = true))
                      }
                    }
                  }
                  HighContrastField(
                    value = lanUrl,
                    onValueChange = { lanUrl = it },
                    label = "LAN-Server-URL (nur RFC-1918 / .local / HTTPS)",
                    pal = pal,
                    modifier = Modifier.fillMaxWidth().testTag("provider_base_url_input"),
                  )
                  StickerButton(
                    text = "LAN-URL speichern",
                    pal = pal,
                    onClick = { onSaveProviderConfig(activeCfg.copy(baseUrl = lanUrl.trim(), enabled = true)) },
                    bg = pal.accent4,
                    fg = pal.ink,
                    fillWidth = true,
                    fontSizeSp = 11,
                  )
                }

                if (activeProv != ProviderKind.LOCAL) {
                  var provKeyInput by remember(activeProv) { mutableStateOf("") }
                  val keyHint = if (activeProv.requiresApiKey) {
                    "${providerShortLabel(activeProv)} API-Key (${activeKeyMasked.ifEmpty { "nicht gesetzt" }})"
                  } else {
                    "Optionaler Bearer-Token (${activeKeyMasked.ifEmpty { "leer" }})"
                  }
                  HighContrastField(
                    value = provKeyInput,
                    onValueChange = { provKeyInput = it },
                    label = keyHint,
                    pal = pal,
                    isPassword = true,
                    modifier = Modifier
                      .fillMaxWidth()
                      .testTag(if (activeProv == ProviderKind.GEMINI) "settings_gemini_key_input" else "provider_apikey_input"),
                  )
                  StickerButton(
                    text = "${providerShortLabel(activeProv)} Key im Tresor sichern",
                    pal = pal,
                    onClick = {
                      onSaveProviderApiKey(activeProv, provKeyInput)
                      provKeyInput = ""
                    },
                    bg = pal.accent1,
                    fg = pal.ink,
                    fillWidth = true,
                    fontSizeSp = 11,
                    modifier = Modifier.testTag(if (activeProv == ProviderKind.GEMINI) "settings_gemini_key_save" else "provider_apikey_save_btn"),
                  )
                }

                StickerButton(
                  text = if (state.testingProvider == activeProv) {
                    "⏳ PRÜFE VERBINDUNG…"
                  } else {
                    "🔍 VERBINDUNG TESTEN & MODELLE ABRUFEN"
                  },
                  pal = pal,
                  onClick = { onTestProvider(activeProv) },
                  bg = pal.primary,
                  fg = pal.primaryFg,
                  fillWidth = true,
                  fontSizeSp = 11,
                  modifier = Modifier.testTag("provider_test_btn"),
                )

                val testMsg = activeTestRes?.messageDe ?: activeCfg.lastTestMessage
                if (testMsg.isNotBlank()) {
                  val ok = activeTestRes?.ok ?: activeCfg.lastTestOk
                  Text(
                    text = "${if (ok == true) "✓" else if (ok == false) "✕" else "•"} $testMsg",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (ok == false) pal.stop else pal.ink,
                    modifier = Modifier.testTag("provider_test_status"),
                  )
                }

                // Models for this provider: fetched live models OR curated presets -> 1-tap assign to Audio/Chat or Vision!
                val modelsForProv = state.discoveredModels[activeProv]?.takeIf { it.isNotEmpty() }
                  ?: presetModelsForProvider(activeProv)
                Text(
                  text = if (state.discoveredModels[activeProv]?.isNotEmpty() == true) {
                    "ABGERUFENE MODELLE (${modelsForProv.size}) · TIPPE FÜR SLOT-ZUWEISUNG:"
                  } else {
                    "EMPFOHLENE MODELLE (${providerShortLabel(activeProv)}):"
                  },
                  fontSize = 11.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.subInk,
                )
                modelsForProv.take(8).forEach { m ->
                  val isAudioSel = if (m.supportsRealtimeAudio) {
                    state.routing.useRealtimeVoiceWhenAvailable &&
                      state.routing.voiceLiveModel?.provider == m.provider &&
                      state.routing.voiceLiveModel?.modelId == m.modelId
                  } else {
                    !state.routing.useRealtimeVoiceWhenAvailable &&
                      state.routing.chatModel.provider == m.provider &&
                      state.routing.chatModel.modelId == m.modelId
                  }
                  val isVisionSel = state.routing.visionModel.provider == m.provider &&
                    state.routing.visionModel.modelId == m.modelId
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Text(
                      text = m.displayName,
                      fontSize = 12.sp,
                      fontWeight = FontWeight.Bold,
                      color = pal.ink,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier.weight(1f),
                    )
                    if (m.supportsChat || m.supportsRealtimeAudio) {
                      StickerButton(
                        text = if (m.supportsRealtimeAudio) "🎙 LIVE" else "🎙 CHAT",
                        pal = pal,
                        onClick = { onSelectVoiceChatModel(m.toSelectionRef(), m.supportsRealtimeAudio) },
                        bg = if (isAudioSel) pal.mint else pal.surface,
                        fg = pal.ink,
                        padV = 5.dp,
                        padH = 7.dp,
                        fontSizeSp = 10,
                        modifier = Modifier.testTag("slot_audio_model_${m.provider.code}_${m.modelId}"),
                      )
                    }
                    if (m.supportsVision) {
                      StickerButton(
                        text = "👁 SEHEN",
                        pal = pal,
                        onClick = { onSelectVisionModel(m.toSelectionRef()) },
                        bg = if (isVisionSel) pal.accent1 else pal.surface,
                        fg = pal.ink,
                        padV = 5.dp,
                        padH = 7.dp,
                        fontSizeSp = 10,
                        modifier = Modifier.testTag("slot_vision_model_${m.provider.code}_${m.modelId}"),
                      )
                    }
                  }
                }
              }
            }

            // ── SPLIT-MODALITY ROUTING SUMMARY (AUDIO/CHAT vs. VISION!) ────
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("routing_summary_card")
                .background(pal.accent4.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                .border(2.dp, pal.ink, RoundedCornerShape(10.dp))
                .padding(10.dp),
            ) {
              Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("GETRENNTE MODUS-SLOTS (AUDIO vs. BILDERKENNUNG)", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink)
                Text(
                  text = "🎙 Sprache / Gespräch: $activeAudioSlotLabel",
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Bold,
                  color = pal.ink,
                  modifier = Modifier.testTag("slot_audio_active_label"),
                )
                Text(
                  text = "👁 Sehen / Kamera: $activeVisionSlotLabel",
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Bold,
                  color = pal.ink,
                  modifier = Modifier.testTag("slot_vision_active_label"),
                )
                Text("LIVE-KAMERA-BRÜCKE:", fontSize = 10.sp, fontWeight = FontWeight.Black, color = pal.subInk)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  LiveVisionBridgeMode.entries.forEach { mode ->
                    val shortLbl = when (mode) {
                      LiveVisionBridgeMode.AUTO -> "Auto"
                      LiveVisionBridgeMode.NATIVE_LIVE_VIDEO -> "Live-Stream"
                      LiveVisionBridgeMode.EXTERNAL_VISION_SLOT -> "Vision-Slot"
                      LiveVisionBridgeMode.DISABLED -> "Aus"
                    }
                    HighContrastChip(
                      selected = state.routing.liveVisionBridge == mode,
                      label = shortLbl,
                      pal = pal,
                    ) { onSetLiveVisionBridge(mode) }
                  }
                }
              }
            }

            // v4.1.0 In-App Consent-Gated Local Model Downloader
            var pendingConsentModelId by rememberSaveable { mutableStateOf<String?>(null) }
            StickerCard(
              pal = pal,
              bgColor = pal.surface,
              modifier = Modifier.testTag("local_model_downloader_card"),
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Text(
                  text = "📦 LOKALE MODELLE DIREKT LADEN (NACH FREIGABE)",
                  fontSize = 12.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.ink,
                  modifier = Modifier.weight(1f),
                )
                StickerButton(
                  text = "↻",
                  pal = pal,
                  onClick = onRefreshLocalModels,
                  bg = pal.bg,
                  fg = pal.ink,
                  padV = 5.dp,
                  padH = 9.dp,
                  fontSizeSp = 11,
                )
              }
              Text(
                text = "Lade Open-Source-KI-Modelle direkt im Smartphone – ohne PC oder Kabel. Downloads starten erst nach deiner ausdrücklichen Freigabe (WLAN empfohlen).",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = pal.subInk,
              )

              LocalModelCatalog.models.forEach { model ->
                val dlState = state.localModelStates.firstOrNull { it.modelId == model.id }
                  ?: ModelDownloadState(
                    modelId = model.id,
                    installed = false,
                    installedBytes = 0L,
                    downloading = false,
                    downloadedBytes = 0L,
                    totalBytes = model.expectedBytes,
                    progressPct = 0,
                    speedMbPerSec = 0f,
                    statusMessage = "Nicht heruntergeladen (${LocalModelCatalog.formatSizeDe(model.expectedBytes)})",
                  )
                val isActiveLlm = model.kind == LocalModelKind.LLM_LITERT &&
                  state.activeLiteRtModelName.equals(model.fileName, ignoreCase = true)
                val rowShape = RoundedCornerShape(pal.radius)

                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(if (dlState.installed) pal.mint.copy(alpha = 0.16f) else pal.bg, rowShape)
                    .border(2.dp, pal.ink, rowShape)
                    .padding(10.dp)
                    .testTag("local_model_item_${model.id}"),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  Text(
                    text = model.titleDe,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black,
                    color = pal.ink,
                  )
                  Text(
                    text = "${LocalModelCatalog.formatSizeDe(model.expectedBytes)} · ab ${model.minRamGb} GB RAM · ${model.license} · ${model.wifiHintDe}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = pal.subInk,
                  )

                  when {
                    dlState.installed -> {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                      ) {
                        Box(
                          modifier = Modifier
                            .background(pal.mint, RoundedCornerShape(6.dp))
                            .border(1.5.dp, pal.ink, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                          Text(
                            text = if (isActiveLlm) "✓ INSTALLIERT & AKTIV" else "✓ INSTALLIERT & BEREIT",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Black,
                            color = pal.ink,
                          )
                        }
                        Text(
                          text = LocalModelCatalog.formatSizeDe(dlState.installedBytes),
                          fontSize = 11.sp,
                          fontWeight = FontWeight.Bold,
                          color = pal.subInk,
                        )
                      }
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                      ) {
                        StickerButton(
                          text = if (isActiveLlm) "✓ Aktiv" else "Aktivieren",
                          pal = pal,
                          onClick = { onActivateLocalModel(model.id) },
                          bg = if (isActiveLlm) pal.mint else pal.primary,
                          fg = if (isActiveLlm) pal.ink else pal.primaryFg,
                          modifier = Modifier.weight(1f).testTag("local_model_activate_${model.id}"),
                          fillWidth = true,
                          padV = 8.dp,
                          fontSizeSp = 11,
                        )
                        StickerButton(
                          text = "Löschen",
                          pal = pal,
                          onClick = { onDeleteLocalModel(model.id) },
                          bg = pal.surface,
                          fg = pal.stop,
                          modifier = Modifier.testTag("local_model_delete_${model.id}"),
                          padV = 8.dp,
                          padH = 12.dp,
                          fontSizeSp = 11,
                        )
                      }
                    }

                    dlState.downloading -> {
                      val frac = (dlState.progressPct.coerceIn(0, 100) / 100f)
                      Box(
                        modifier = Modifier
                          .fillMaxWidth()
                          .height(14.dp)
                          .clip(RoundedCornerShape(6.dp))
                          .background(pal.surface)
                          .border(2.dp, pal.ink, RoundedCornerShape(6.dp)),
                      ) {
                        Box(
                          modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(14.dp)
                            .background(pal.mint),
                        )
                      }
                      val speedStr = if (dlState.speedMbPerSec > 0.05f) {
                        " · %.1f MB/s".format(dlState.speedMbPerSec)
                      } else {
                        ""
                      }
                      Text(
                        text = "${dlState.progressPct}% · ${LocalModelCatalog.formatSizeDe(dlState.downloadedBytes)} / ${LocalModelCatalog.formatSizeDe(dlState.totalBytes)}$speedStr",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = pal.ink,
                      )
                      StickerButton(
                        text = "✕ Abbrechen (pausierbar)",
                        pal = pal,
                        onClick = { onCancelLocalModelDownload(model.id) },
                        bg = pal.surface,
                        fg = pal.stop,
                        fillWidth = true,
                        padV = 8.dp,
                        fontSizeSp = 11,
                        modifier = Modifier.testTag("local_model_cancel_${model.id}"),
                      )
                    }

                    else -> {
                      if (!dlState.error.isNullOrBlank()) {
                        Text(
                          text = "⚠ ${dlState.error}",
                          fontSize = 11.sp,
                          fontWeight = FontWeight.Bold,
                          color = pal.stop,
                        )
                      } else if (dlState.downloadedBytes > 0L) {
                        Text(
                          text = dlState.statusMessage,
                          fontSize = 11.sp,
                          fontWeight = FontWeight.SemiBold,
                          color = pal.subInk,
                        )
                      }

                      if (pendingConsentModelId == model.id) {
                        Column(
                          modifier = Modifier
                            .fillMaxWidth()
                            .background(pal.accent4.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                            .padding(8.dp),
                          verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                          Text(
                            text = "Freigabe bestätigen: ${model.fileName} (${LocalModelCatalog.formatSizeDe(model.expectedBytes)}) wird über HTTPS geladen (${model.wifiHintDe}). Nach dem Download bindet Microduck das Modell automatisch ein.",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = pal.ink,
                          )
                          Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                          ) {
                            StickerButton(
                              text = "✓ Freigeben & laden",
                              pal = pal,
                              onClick = {
                                pendingConsentModelId = null
                                onStartLocalModelDownload(model.id, true)
                              },
                              bg = pal.mint,
                              fg = pal.ink,
                              modifier = Modifier.weight(1f).testTag("local_model_confirm_${model.id}"),
                              fillWidth = true,
                              padV = 8.dp,
                              fontSizeSp = 11,
                            )
                            StickerButton(
                              text = "Abbrechen",
                              pal = pal,
                              onClick = { pendingConsentModelId = null },
                              bg = pal.surface,
                              fg = pal.ink,
                              padV = 8.dp,
                              padH = 10.dp,
                              fontSizeSp = 11,
                            )
                          }
                        }
                      } else {
                        StickerButton(
                          text = if (dlState.downloadedBytes > 0L) {
                            "⬇ Download fortsetzen & einbinden"
                          } else {
                            "⬇ Nach Freigabe laden & einbinden"
                          },
                          pal = pal,
                          onClick = { pendingConsentModelId = model.id },
                          bg = pal.primary,
                          fg = pal.primaryFg,
                          fillWidth = true,
                          padV = 9.dp,
                          fontSizeSp = 11,
                          modifier = Modifier.testTag("local_model_download_${model.id}"),
                        )
                      }
                    }
                  }
                }
              }
            }

            // On-Device LiteRT-LM (.litertlm) Cache Management
            Text("ON-DEVICE GEMMA 4 (.LITERTLM):", fontSize = 12.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            Text(state.liteRtStatus, fontSize = 12.sp, color = pal.subInk)
            if (state.cachedLiteRtModels.isNotEmpty()) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.cachedLiteRtModels.forEach { m ->
                  HighContrastChip(selected = state.activeLiteRtModelName == m.name, label = "${m.name} (${m.sizeMb} MiB)", pal = pal) {
                    onSelectCachedLiteRt(m.name)
                  }
                }
              }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(text = ".litertlm wählen", pal = pal, onClick = { safPicker.launch(arrayOf("*/*")) }, bg = pal.primary, fg = pal.primaryFg, modifier = Modifier.weight(1f), fillWidth = true, fontSizeSp = 11)
              if (state.cachedLiteRtModels.isNotEmpty()) {
                StickerButton(text = "Cache leeren", pal = pal, onClick = onClearLiteRtCache, fontSizeSp = 11)
              }
            }

            var customProv by remember { mutableStateOf(ProviderKind.OPENAI) }
            var customName by remember { mutableStateOf("") }
            var customLabel by remember { mutableStateOf("") }
            Text("EIGENES MODELL HINZUFÜGEN:", fontSize = 12.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              ProviderKind.entries.forEach { pk ->
                HighContrastChip(selected = customProv == pk, label = providerShortLabel(pk), pal = pal) { customProv = pk }
              }
            }
            HighContrastField(value = customName, onValueChange = { customName = it }, label = "Modell-ID (z. B. gpt-6.1-terra / claude-sonnet-4-6)", pal = pal, modifier = Modifier.fillMaxWidth())
            HighContrastField(value = customLabel, onValueChange = { customLabel = it }, label = "Anzeigename (optional)", pal = pal, modifier = Modifier.fillMaxWidth())
            StickerButton(text = "Modell speichern", pal = pal, onClick = { onAddCustomModel(customProv, customName, customLabel); customName = ""; customLabel = "" }, bg = pal.primary, fg = pal.primaryFg, fillWidth = true)
          }

          // 3. AUDIO, MIKRO & STIMME (Moved cleanly out of ENTE!)
          val micTxt = if (state.useDuckMic) "Ente" else "Handy"
          val spkTxt = if (state.useDuckSpeaker) "Ente" else "Handy"
          CollapsibleAccordionCard(
            title = "3 · 🔊 ${i18n.tFor(lang, "settings.acc_audio")}",
            summary = "Mikro: $micTxt · Ton: $spkTxt · ${state.duckVolumePct}%",
            expanded = openAccordion == "audio",
            onToggle = { openAccordion = if (openAccordion == "audio") "" else "audio" },
            pal = pal,
            headerTag = "acc_audio_header",
            contentTag = "acc_audio_content",
          ) {
            Text("Lege fest, ob die Ente selbst oder dein Handy hört & spricht:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = "MIKRO: 🦆 ENTE",
                pal = pal,
                onClick = { if (!state.useDuckMic) onToggleAudioRoute("mic") },
                bg = if (state.useDuckMic) pal.mint else pal.surface,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_route_mic_duck"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "MIKRO: 📱 HANDY",
                pal = pal,
                onClick = { if (state.useDuckMic) onToggleAudioRoute("mic") },
                bg = if (!state.useDuckMic) pal.accent1 else pal.surface,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_route_mic_phone"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = "TON: 🦆 ENTE",
                pal = pal,
                onClick = { if (!state.useDuckSpeaker) onToggleAudioRoute("speaker") },
                bg = if (state.useDuckSpeaker) pal.mint else pal.surface,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_route_spk_duck"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "TON: 📱 HANDY",
                pal = pal,
                onClick = { if (state.useDuckSpeaker) onToggleAudioRoute("speaker") },
                bg = if (!state.useDuckSpeaker) pal.accent1 else pal.surface,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_route_spk_phone"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(
                text = "🔊 Ton testen",
                pal = pal,
                onClick = onTestDuckSpeaker,
                bg = pal.mint,
                fg = pal.ink,
                modifier = Modifier.weight(1f).testTag("settings_test_duck_speaker_btn"),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
              StickerButton(
                text = "🎙 Audio-Assistent",
                pal = pal,
                onClick = { audioWizardOpen = true },
                bg = pal.accent3,
                fg = pal.ink,
                modifier = Modifier.weight(1f),
                fillWidth = true,
                padV = 9.dp,
                fontSizeSp = 11,
              )
            }
            Text("HOCHDEUTSCHE OFFLINE-STIMME:", fontSize = 12.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(text = "Stimme anhören", pal = pal, onClick = onPreviewDeVoice, bg = pal.accent4, fg = pal.ink, modifier = Modifier.weight(1f), fillWidth = true, fontSizeSp = 11)
              StickerButton(text = "Offline-TTS testen", pal = pal, onClick = onTtsProbe, bg = pal.accent1, fg = pal.ink, modifier = Modifier.weight(1f).testTag("tts_probe_button"), fillWidth = true, fontSizeSp = 11)
            }
            Text(state.ttsProbeStatus, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.ink, modifier = Modifier.testTag("tts_probe_status"))
            if (state.availableDeVoices.isNotEmpty()) {
              FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.availableDeVoices.take(8).forEach { vName ->
                  val short = vName.removePrefix("de-de-x-").removeSuffix("-local").uppercase()
                  HighContrastChip(selected = state.selectedDeVoice == vName, label = short, pal = pal) {
                    onSelectDeVoice(vName)
                  }
                }
              }
            }
          }

          // 4. SICHERHEIT & DATENSCHUTZ
          val modeWord = when {
            state.operatingLevel.level >= 3 -> "Laufen"
            state.operatingLevel.level == 2 -> "Kopf"
            else -> "Ruhe"
          }
          CollapsibleAccordionCard(
            title = "4 · 🛡 ${i18n.tFor(lang, "settings.acc_safety")}",
            summary = "Modus: $modeWord · Kamera ${if (state.cameraEnabled) "an" else "aus"} · ${if (state.hostOwnsControl) "Smartphone" else "Windows"}",
            expanded = openAccordion == "safety",
            onToggle = { openAccordion = if (openAccordion == "safety") "" else "safety" },
            pal = pal,
            headerTag = "acc_safety_header",
            contentTag = "acc_safety_content",
          ) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
              HighContrastChip(selected = state.cameraEnabled, label = "Kamera an", pal = pal) { onToggleSensor("camera") }
              HighContrastChip(selected = state.speechEnabled, label = "Stimme an", pal = pal) { onToggleSensor("speech") }
              HighContrastChip(selected = state.personRecognitionEnabled, label = "Gesichtserkennung", pal = pal) { onToggleSensor("personRec") }
              HighContrastChip(selected = state.guestMode, label = "Gastmodus", pal = pal) { onToggleSensor("guest") }
            }
            StickerButton(
              text = if (state.hostOwnsControl) "Steuerung an Windows abgeben" else "Steuerung am Smartphone übernehmen",
              pal = pal,
              onClick = onToggleHandover,
              fillWidth = true,
              fontSizeSp = 11,
            )
          }

          // 5. SPRACHE, DARSTELLUNG & APP (5-Language Switcher + Theme Switcher)
          CollapsibleAccordionCard(
            title = "5 · 🎨 ${i18n.tFor(lang, "settings.acc_appearance")}",
            summary = "${lang.flag} ${lang.nativeName} · ${if (state.uiTheme == "sketchbook") "Pop-Art Sketchbook" else "Memphis Synth-Pop"}",
            expanded = openAccordion == "theme",
            onToggle = { openAccordion = if (openAccordion == "theme") "" else "theme" },
            pal = pal,
            headerTag = "acc_theme_header",
            contentTag = "acc_theme_content",
          ) {
            Text(
              text = "🌍 ${i18n.tFor(lang, "settings.language_title").uppercase()}",
              fontSize = 12.sp,
              fontWeight = FontWeight.Black,
              color = pal.subInk,
            )
            Text(
              text = i18n.tFor(lang, "settings.language_subtitle"),
              fontSize = 11.sp,
              fontWeight = FontWeight.SemiBold,
              color = pal.subInk,
            )
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              SupportedLanguage.entries.forEach { optLang ->
                HighContrastChip(
                  selected = lang == optLang,
                  label = "${optLang.flag} ${optLang.nativeName}",
                  pal = pal,
                  modifier = Modifier.testTag("lang_chip_${optLang.code}"),
                ) {
                  onSelectLanguage(optLang)
                }
              }
            }
            StickerButton(
              text = "${i18n.tFor(lang, "settings.theme_switch")} (${pal.name})",
              pal = pal,
              onClick = onToggleTheme,
              bg = pal.accent1,
              fg = pal.ink,
              fillWidth = true,
              modifier = Modifier.testTag("settings_theme_toggle"),
            )
            StickerButton(
              text = i18n.tFor(lang, "settings.pin_shortcut"),
              pal = pal,
              onClick = { requestPinMicroduckShortcut(context) },
              bg = pal.accent4,
              fg = pal.ink,
              fillWidth = true,
              modifier = Modifier.testTag("settings_pin_shortcut"),
            )
            StickerButton(
              text = "📖 ${i18n.tFor(lang, "onboarding.btn_reopen")}",
              pal = pal,
              onClick = {
                settingsOpen = false
                onReopenOnboarding()
              },
              bg = pal.accent3,
              fg = pal.ink,
              fillWidth = true,
              modifier = Modifier.testTag("settings_reopen_onboarding"),
            )
          }

          // 6. BACKUP & GERÄTEWECHSEL
          var syncPass by remember { mutableStateOf("") }
          var syncBundle by remember { mutableStateOf("") }
          CollapsibleAccordionCard(
            title = "6 · 📦 ${i18n.tFor(lang, "settings.acc_backup")}",
            summary = "Verschlüsseltes .mduck Paket (ohne Keys & Fotos)",
            expanded = openAccordion == "backup",
            onToggle = { openAccordion = if (openAccordion == "backup") "" else "backup" },
            pal = pal,
            headerTag = "acc_backup_header",
            contentTag = "acc_backup_content",
          ) {
            HighContrastField(value = syncPass, onValueChange = { syncPass = it }, label = "Passwort (mind. 6 Zeichen)", pal = pal, isPassword = true, modifier = Modifier.fillMaxWidth().testTag("backup_pass_input"))
            HighContrastField(value = syncBundle, onValueChange = { syncBundle = it }, label = "Export-/Import-Paket", pal = pal, modifier = Modifier.fillMaxWidth().testTag("backup_bundle_input"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              StickerButton(text = "Export", pal = pal, onClick = { syncBundle = onExportSync(syncPass) }, bg = pal.primary, fg = pal.primaryFg, modifier = Modifier.weight(1f).testTag("backup_export_btn"), fillWidth = true)
              StickerButton(text = "Import", pal = pal, onClick = { onImportSync(syncBundle, syncPass) }, bg = pal.accent1, fg = pal.ink, modifier = Modifier.weight(1f).testTag("backup_import_btn"), fillWidth = true)
            }
            if (state.syncOutput.isNotEmpty()) Text(state.syncOutput, fontSize = 12.sp, color = pal.ink, modifier = Modifier.testTag("backup_sync_output"))
          }

          // 7. DIAGNOSE & ENTWICKLER (All dev tools & status probes neatly tucked away!)
          CollapsibleAccordionCard(
            title = "7 · 🛠 ${i18n.tFor(lang, "settings.acc_diag")}",
            summary = "Entwicklermodus ${if (state.devMode) "an" else "aus"} · Build ${BuildConfig.VERSION_NAME}",
            expanded = openAccordion == "diag",
            onToggle = { openAccordion = if (openAccordion == "diag") "" else "diag" },
            pal = pal,
            headerTag = "acc_diag_header",
            contentTag = "acc_diag_content",
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(
                checked = state.devMode,
                onCheckedChange = { onToggleSensor("dev") },
                colors = cbColors,
                modifier = Modifier.testTag("settings_dev_checkbox"),
              )
              Text("Entwicklungsmodus (Live-Faktoren & Build anzeigen)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pal.ink)
            }
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(statusText, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.ink, modifier = Modifier.weight(1f).testTag("status_text"))
              Spacer(Modifier.width(8.dp))
              StickerButton(text = "Prüfen", pal = pal, onClick = onDiagnosticClick, bg = pal.accent3, fg = pal.ink, padV = 8.dp, padH = 12.dp, modifier = Modifier.testTag("status_toggle_button"))
            }
            StickerButton(text = "DuFlex-Neugier testen", pal = pal, onClick = onDuFlexProbe, bg = pal.accent3, fg = pal.ink, fillWidth = true, fontSizeSp = 11)
            Text("Entscheidung: ${state.lastDecision}", fontSize = 12.sp, color = pal.subInk)
            Text("Build: ${BuildConfig.BUILD_TAG} · ${Build.MODEL}", fontSize = 11.sp, color = pal.subInk, modifier = Modifier.testTag("build_tag"))
            Text("OFFLINE-TESTKARTE:", fontSize = 12.sp, fontWeight = FontWeight.Black, color = pal.subInk)
            state.offlineCardNotes.forEach { (k, v) ->
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("$k: $v", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.ink)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  StickerButton(text = "OK", pal = pal, onClick = { onMarkOfflineCard(k, "bestanden") }, bg = pal.accent1, fg = pal.ink, padV = 4.dp, padH = 8.dp, fontSizeSp = 10)
                  StickerButton(text = "Fail", pal = pal, onClick = { onMarkOfflineCard(k, "fehlgeschlagen") }, bg = pal.stop, fg = Color.White, padV = 4.dp, padH = 8.dp, fontSizeSp = 10)
                }
              }
            }
          }
        } else {
          when (selectedTab) {
            0 -> {
              // ══════════════════════════════════════════════════════════════
              // TAB 1: ENTE — Calm, Iconic Everyday Home (Zero Clutter!)
              // ══════════════════════════════════════════════════════════════
              StickerCard(pal, bgColor = pal.heroBg, shadowColor = pal.heroShadow) {
                Row(
                  horizontalArrangement = Arrangement.spacedBy(12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  HandDrawnDuckHero(
                    mood = state.petState.mood,
                    isMemphis = pal.isMemphis,
                    modifier = Modifier.testTag("ente_hero_duck"),
                  ) {
                    onUtterance("Quak")
                  }
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                      Box(
                        modifier = Modifier
                          .testTag("ente_mood_chip")
                          .background(pal.accent1, RoundedCornerShape(6.dp))
                          .border(2.dp, pal.ink, RoundedCornerShape(6.dp))
                          .clickable { moodExpanded = !moodExpanded }
                          .padding(horizontal = 8.dp, vertical = 4.dp)
                      ) {
                        Text("${state.petState.mood.labelDe.uppercase()} ▾", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink)
                      }
                      val audioProv = if (state.routing.useRealtimeVoiceWhenAvailable && state.routing.voiceLiveModel != null) {
                        state.routing.voiceLiveModel.provider
                      } else {
                        state.routing.chatModel.provider
                      }
                      val engineLabel = when {
                        !state.allowCloud && audioProv.isCloud -> "LOKAL · GEMMA 4"
                        audioProv == ProviderKind.LOCAL -> "LOKAL · GEMMA 4"
                        state.routing.useRealtimeVoiceWhenAvailable && state.liveProvider == LiveProvider.OPENAI_REALTIME -> "OPENAI LIVE"
                        state.routing.useRealtimeVoiceWhenAvailable && state.liveProvider == LiveProvider.GEMINI_LIVE -> "GEMINI LIVE"
                        else -> "${providerShortLabel(audioProv).uppercase()} · 👁 ${providerShortLabel(state.routing.visionModel.provider).uppercase()}"
                      }
                      Box(
                        modifier = Modifier
                          .testTag("ente_engine_badge")
                          .background(pal.accent4, RoundedCornerShape(6.dp))
                          .border(2.dp, pal.ink, RoundedCornerShape(6.dp))
                          .clickable { openSettingsSection("ai") }
                          .padding(horizontal = 8.dp, vertical = 4.dp)
                      ) {
                        Text(engineLabel, fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink)
                      }
                      if (state.recognizedPersonName.isNotBlank()) {
                        Box(
                          modifier = Modifier
                            .testTag("ente_person_badge")
                            .background(pal.mint, RoundedCornerShape(6.dp))
                            .border(2.dp, pal.ink, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                          Text("👤 ${state.recognizedPersonName.uppercase()}", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.ink)
                        }
                      }
                    }
                    Box(
                      modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White, RoundedCornerShape(10.dp))
                        .border(2.5.dp, pal.ink, RoundedCornerShape(10.dp))
                        .padding(11.dp)
                    ) {
                      Text(
                        state.lastReply,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = pal.ink,
                        modifier = Modifier.testTag("ente_reply_bubble"),
                      )
                    }
                  }
                }

                if (moodExpanded) {
                  Spacer(Modifier.height(4.dp))
                  val p = state.petState
                  val rows = listOf(
                    "Neugier" to p.curiosity, "Aufmerk." to p.attention, "Energie" to p.energy,
                    "Spieltrieb" to p.playfulness, "Vertrauen" to p.familiarity, "Langeweile" to p.boredom,
                    "Unsicher" to p.uncertainty, "Stimmung" to p.valence, "Müde" to p.fatigue,
                  )
                  Column(modifier = Modifier.testTag("ente_mood_bars"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.chunked(3).forEach { chunk ->
                      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        chunk.forEach { (name, v) ->
                          Column(Modifier.weight(1f)) {
                            Text("$name ${(v * 100).toInt()}%", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = pal.heroFg)
                            Box(Modifier.fillMaxWidth().height(7.dp).background(Color(0xFFE5DFD2), RoundedCornerShape(3.dp))) {
                              Box(Modifier.fillMaxWidth(v.coerceIn(0f, 1f)).height(7.dp).background(pal.accent2, RoundedCornerShape(3.dp)))
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }

              // ONE HERO TALK BUTTON + ONE COMPACT VOLUME OVERLAY BUTTON
              val talkLabel = when {
                state.liveConnected -> "■ ${i18n.tFor(lang, "duck_home.talk_end")}"
                state.localListening -> "🔴 ${i18n.tFor(lang, "duck_home.listening")} (${i18n.tFor(lang, "nav.stop")})"
                state.localSpeaking -> "🔊 ${i18n.tFor(lang, "duck_home.speaking")} (${i18n.tFor(lang, "nav.stop")})"
                else -> "🎙 ${if (lang == SupportedLanguage.DE) "SPRECHEN" else i18n.tFor(lang, "duck_home.talk_start")}"
              }
              val talkBg = when {
                state.liveConnected || state.localListening -> pal.stop
                state.localSpeaking -> pal.accent2
                else -> pal.accent2
              }
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                StickerButton(
                  text = talkLabel,
                  pal = pal,
                  onClick = triggerSmartTalk,
                  bg = talkBg,
                  fg = Color.White,
                  padV = 16.dp,
                  fontSizeSp = 15,
                  fillWidth = true,
                  modifier = Modifier.weight(1f).testTag("ente_talk_button"),
                )
                StickerButton(
                  text = if (state.duckVolumePct == 0) "🔇 0%" else "🔊 ${state.duckVolumePct}%",
                  pal = pal,
                  onClick = { volumeOverlayOpen = true },
                  bg = pal.accent1,
                  fg = pal.ink,
                  padV = 16.dp,
                  padH = 14.dp,
                  fontSizeSp = 13,
                  modifier = Modifier.testTag("ente_volume_button"),
                )
              }

              if (state.localPartialStt.isNotEmpty() || (state.liveConnected && state.liveUserTranscript.isNotEmpty())) {
                val liveLine = state.localPartialStt.ifEmpty { "Du: ${state.liveUserTranscript}" }
                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White, RoundedCornerShape(8.dp))
                    .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                  Text(liveLine, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.ink)
                }
              }

              // 3 Self-Explanatory Everyday Modes (replaces ST.1/ST.2/ST.3 confusion!)
              EverydayModeStripCard(
                level = state.operatingLevel,
                pal = pal,
                i18n = i18n,
                language = lang,
                onSelectRuhe = { onSetLevel(OperatingLevel.DIAGNOSTIC, false) },
                onSelectKopf = { onSetLevel(OperatingLevel.SEATED_COMPANION, false) },
                onRequestLaufen = { requestWalkingOrRun {} },
              )

              // 3 Tactile Quick Actions (all verified working!)
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StickerButton(
                  text = if (lang == SupportedLanguage.DE) "QUAK!" else "${i18n.tFor(lang, "duck_home.quick_quack")}!",
                  pal = pal,
                  onClick = { onUtterance("Quak") },
                  bg = pal.accent4,
                  fg = pal.ink,
                  modifier = Modifier.weight(1f).testTag("ente_quick_quak"),
                  fillWidth = true,
                )
                StickerButton(
                  text = if (lang == SupportedLanguage.DE) "SCHAU!" else i18n.tFor(lang, "duck_home.quick_look"),
                  pal = pal,
                  onClick = {
                    if (state.operatingLevel == OperatingLevel.DIAGNOSTIC) {
                      onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                    }
                    onUtterance("Schau mich an")
                  },
                  bg = pal.accent1,
                  fg = pal.ink,
                  modifier = Modifier.weight(1f).testTag("ente_quick_schau"),
                  fillWidth = true,
                )
                StickerButton(
                  text = if (lang == SupportedLanguage.DE) "BRAV!" else i18n.tFor(lang, "duck_home.quick_good"),
                  pal = pal,
                  onClick = { onUtterance("Brav gemacht!") },
                  bg = pal.accent2,
                  fg = Color.White,
                  modifier = Modifier.weight(1f).testTag("ente_quick_brav"),
                  fillWidth = true,
                )
              }

              // v4.0 Compact Pocket Mode & Proactive Living Companion Toggle Row
              StickerCard(pal, bgColor = Color(0xFFFDFBF7)) {
                Text(
                  "🎒 HOSENTASCHEN-MODUS & LEBENDIGES HAUSTIER",
                  fontWeight = FontWeight.Black,
                  fontSize = 11.sp,
                  color = pal.subInk,
                )
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                  StickerButton(
                    text = if (state.pocketModeActive) "🎒 TASCHE: AN" else "🎒 TASCHE: AUS",
                    pal = pal,
                    onClick = onTogglePocketMode,
                    bg = if (state.pocketModeActive) pal.mint else pal.surface,
                    fg = pal.ink,
                    padV = 9.dp,
                    padH = 8.dp,
                    fontSizeSp = 11,
                    fillWidth = true,
                    modifier = Modifier.weight(1f).testTag("ente_pocket_toggle"),
                  )
                  StickerButton(
                    text = if (state.proactivePetEnabled) "🦆 HAUSTIER: AN" else "🦆 HAUSTIER: AUS",
                    pal = pal,
                    onClick = { onToggleProactivePet(!state.proactivePetEnabled) },
                    bg = if (state.proactivePetEnabled) pal.accent3 else pal.surface,
                    fg = pal.ink,
                    padV = 9.dp,
                    padH = 8.dp,
                    fontSizeSp = 11,
                    fillWidth = true,
                    modifier = Modifier.weight(1f).testTag("ente_proactive_toggle"),
                  )
                }
                val v4StatusLine = listOf(
                  state.pocketStatusDe.takeIf { state.pocketModeActive && it.isNotBlank() },
                  state.lastProactiveNote.takeIf { state.proactivePetEnabled && it.isNotBlank() },
                ).filterNotNull().joinToString(" · ")
                if (v4StatusLine.isNotEmpty()) {
                  Text(v4StatusLine, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
                }
              }

              if (state.devMode) {
                Text("Dev: ${state.lastDecision} · ${BuildConfig.BUILD_TAG}", fontSize = 11.sp, color = pal.subInk)
              }
            }

            1 -> {
              // ══════════════════════════════════════════════════════════════
              // TAB 2: STEUERN — Live Camera + 3 Modes + Atari Joystick
              // ══════════════════════════════════════════════════════════════
              StickerCard(pal, modifier = Modifier.testTag("steuern_camera_box")) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    if (state.mediaConnected) "● LIVE-KAMERA (${state.robotName.uppercase()})" else "● LIVE-KAMERA DER ENTE",
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    color = pal.ink,
                  )
                  if (state.liveDuckConnected) {
                    StickerButton(text = "↻ KAMERA", pal = pal, onClick = onReopenMedia, bg = pal.accent1, fg = pal.ink, padV = 4.dp, padH = 8.dp, fontSizeSp = 10)
                  }
                }
                if (state.mediaWsUrl == null) {
                  Box(
                    modifier = Modifier
                      .fillMaxWidth()
                      .height(145.dp)
                      .clip(RoundedCornerShape(10.dp))
                      .background(Color(0xFF111116), RoundedCornerShape(10.dp))
                      .border(2.5.dp, pal.ink, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                  ) {
                    Column(
                      modifier = Modifier.padding(12.dp),
                      horizontalAlignment = Alignment.CenterHorizontally,
                      verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                      Text(
                        text = state.cameraStreamStatus,
                        color = Color(0xFF38E8F8),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                      )
                      StickerButton(
                        text = if (state.hasSetupCode) "VERBINDEN" else "ENTE KOPPELN",
                        pal = pal,
                        onClick = {
                          if (state.hasSetupCode) requestConnectWithLocalNet() else openSettingsSection("pairing")
                        },
                        bg = pal.primary,
                        fg = pal.primaryFg,
                        padV = 7.dp,
                        padH = 12.dp,
                        fontSizeSp = 11,
                      )
                    }
                  }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = i18n.tFor(lang, "control.what_do_you_see"),
                    pal = pal,
                    onClick = {
                      if (state.mediaConnected) webRtcController.captureFrame("vision")
                      else visionPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    bg = pal.primary,
                    fg = pal.primaryFg,
                    modifier = Modifier.weight(1f).testTag("steuern_vision_button"),
                    fillWidth = true,
                    fontSizeSp = 12,
                  )
                  StickerButton(
                    text = i18n.tFor(lang, "control.who_is_there"),
                    pal = pal,
                    onClick = {
                      if (state.mediaConnected) webRtcController.captureFrame("face")
                      else testPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    bg = pal.accent1,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("steuern_face_button"),
                    fillWidth = true,
                    fontSizeSp = 12,
                  )
                }
                Text(
                  state.lastReply,
                  fontSize = 13.sp,
                  fontWeight = FontWeight.Bold,
                  color = pal.ink,
                  modifier = Modifier.testTag("steuern_reply_text"),
                )
              }

              // v3.0 Sub-Tab Switcher inside STEUERN: Joystick | Aufmerksamkeit | Controller & Hilfe
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                StickerButton(
                  text = "🕹 ${i18n.tFor(lang, "control.sub_joystick")}",
                  pal = pal,
                  onClick = { steuernSubTab = 0 },
                  bg = if (steuernSubTab == 0) pal.primary else pal.surface,
                  fg = if (steuernSubTab == 0) pal.primaryFg else pal.ink,
                  modifier = Modifier.weight(1f).testTag("steuern_sub_joystick"),
                  fillWidth = true,
                  padV = 8.dp,
                  padH = 4.dp,
                  fontSizeSp = 10,
                )
                StickerButton(
                  text = "👁 ${if (lang == SupportedLanguage.DE) "BLICK" else i18n.tFor(lang, "control.sub_attention")}",
                  pal = pal,
                  onClick = { steuernSubTab = 1 },
                  bg = if (steuernSubTab == 1) pal.accent1 else pal.surface,
                  fg = pal.ink,
                  modifier = Modifier.weight(1f).testTag("steuern_sub_attention"),
                  fillWidth = true,
                  padV = 8.dp,
                  padH = 4.dp,
                  fontSizeSp = 10,
                )
                StickerButton(
                  text = "🎮 ${if (lang == SupportedLanguage.DE) "GAMEPAD" else i18n.tFor(lang, "control.sub_controller")}",
                  pal = pal,
                  onClick = { steuernSubTab = 2 },
                  bg = if (steuernSubTab == 2) pal.accent3 else pal.surface,
                  fg = pal.ink,
                  modifier = Modifier.weight(1f).testTag("steuern_sub_controller"),
                  fillWidth = true,
                  padV = 8.dp,
                  padH = 4.dp,
                  fontSizeSp = 10,
                )
              }

              if (steuernSubTab == 0) {
              EverydayModeStripCard(
                level = state.operatingLevel,
                pal = pal,
                i18n = i18n,
                language = lang,
                onSelectRuhe = {
                  joystickDriveMode = false
                  onSetLevel(OperatingLevel.DIAGNOSTIC, false)
                },
                onSelectKopf = {
                  joystickDriveMode = false
                  onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                },
                onRequestLaufen = { requestWalkingOrRun {} },
              )

              StickerCard(pal) {
                Text("ATARI-STEUERUNG · JOYSTICK & BUTTONS", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Ziehen steuert live · Loslassen stoppt automatisch.", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
                if (state.operatingLevel.level >= OperatingLevel.SUPERVISED_PLAY.level) {
                  StickerButton(
                    text = "⚡ AUFSTEHEN / MOTOREN AN",
                    pal = pal,
                    onClick = { onBuiltinSkill("wake_motors") },
                    bg = pal.mint,
                    fg = pal.ink,
                    padV = 9.dp,
                    fontSizeSp = 11,
                    fillWidth = true,
                    modifier = Modifier.testTag("steuern_wake_motors_button"),
                  )
                }
                AtariJoystickDeck(
                  pal = pal,
                  driveMode = joystickDriveMode,
                  onToggleMode = { wantDrive ->
                    if (wantDrive) {
                      requestWalkingOrRun { joystickDriveMode = true }
                    } else {
                      if (state.operatingLevel == OperatingLevel.DIAGNOSTIC) {
                        onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                      }
                      joystickDriveMode = false
                    }
                  },
                  onStickMove = { nx, ny ->
                    if (joystickDriveMode) {
                      onDriveSteer(ny * 0.30f, -nx * 0.85f)
                    } else {
                      onHeadSteer(-ny * 0.60f, -nx * 0.75f)
                    }
                  },
                  onStickRelease = {
                    if (joystickDriveMode) onDriveSteer(0f, 0f)
                  },
                  onRedButton = { btn ->
                    when (btn) {
                      "sit" -> requestWalkingOrRun {
                        onUtterance(if (state.posture.code == "sitting") "Steh auf" else "Sitz")
                      }
                      "center" -> {
                        if (state.operatingLevel == OperatingLevel.DIAGNOSTIC) {
                          onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                        }
                        onHeadSteer(-0.34f, 0f)
                      }
                      "nod", "head_tilt" -> {
                        if (state.operatingLevel == OperatingLevel.DIAGNOSTIC) {
                          onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                        }
                        onBuiltinSkill(btn)
                      }
                      else -> onBuiltinSkill(btn)
                    }
                  },
                )
                if (state.lastTeleopLine.isNotEmpty()) {
                  Text("Aktiv: ${state.lastTeleopLine}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = pal.subInk)
                }
              }
              } else if (steuernSubTab == 1) {
                AttentionTrackingPanel(
                  uiTheme = state.uiTheme,
                  activeMode = state.attentionMode,
                  overlayState = state.trackingOverlay,
                  gazeConfig = state.faceGazeConfig,
                  liveDuckConnected = state.liveDuckConnected,
                  hasPersonDetector = state.capabilities.hasPersonDetector,
                  onSelectMode = onSelectAttentionMode,
                  onUpdateGazeConfig = onUpdateFaceGazeConfig,
                  onResetGazeNeutral = onResetFaceGazeNeutral,
                )
              } else {
                ControllerHelpAndConfigPanel(
                  uiTheme = state.uiTheme,
                  bindings = state.padBindings,
                  installedSkills = state.installedSkills,
                  profiles = state.controllerProfiles,
                  activeDpadMode = state.activeDpadMode,
                  isLiveModeFromRobot = state.isLiveDpadModeFromRobot,
                  liveDuckConnected = state.liveDuckConnected,
                  onSelectDpadMode = onSelectDpadMode,
                  onBindButton = onBindPadButton,
                  onResetButton = onResetPadButton,
                  onResetAllButtons = onResetAllPadButtons,
                  onRefreshBindings = onRefreshPadBindings,
                  onApplyProfile = onApplyControllerProfile,
                  onCreateProfile = onCreateControllerProfile,
                  onDeleteProfile = onDeleteControllerProfile,
                  onTriggerCoordinatedGrab = onTriggerCoordinatedGrab,
                  onTriggerOpenBeak = onTriggerOpenBeak,
                )
              }
            }

            2 -> {
              // ══════════════════════════════════════════════════════════════
              // TAB 3: SKILLS — Dynamic Control, HF Community Hub, ONNX Import & Sequence Builder
              // ══════════════════════════════════════════════════════════════
              SkillsHubAndBuilderPanel(
                uiTheme = state.uiTheme,
                capabilities = state.capabilities,
                catalogItems = state.catalogItems,
                catalogLoading = state.catalogLoading,
                catalogError = state.catalogError,
                installedSkills = state.installedSkills,
                favorites = state.favoriteSkills,
                communityOptIn = state.communitySkillsOptIn,
                installProgress = state.skillInstallProgress,
                customSequences = state.customSequences,
                activeSequenceId = state.activeSequenceId,
                liveDuckConnected = state.liveDuckConnected,
                currentPosture = state.posture,
                onRefreshCatalog = onRefreshSkillCatalog,
                onToggleCommunityOptIn = onToggleCommunityOptIn,
                onInstallSkill = onInstallHubSkill,
                onUninstallSkill = onUninstallSkill,
                onExecuteSkill = onExecuteSkill,
                onToggleFavorite = onToggleFavoriteSkill,
                onOpenControllerConfigForSkill = {
                  selectedTab = 1
                  steuernSubTab = 2
                },
                onImportLocalOnnx = { onnxSkillPicker.launch(arrayOf("*/*")) },
                onImportFromHfRepo = onImportFromHfRepo,
                onSaveSequence = onSaveSequence,
                onSaveUnifiedTrick = onSaveUnifiedTrick,
                onDeleteSequence = onDeleteSequence,
                onRunSequence = onRunSequence,
                onStopSequence = onStopSequence,
                onOpenDetailItem = { hoistedSkillDetailItem = it },
              )
            }

            3 -> {
              // ══════════════════════════════════════════════════════════════
              // TAB 4: SPIELEN — Grouped by Seated vs Walking + Stop Button
              // ══════════════════════════════════════════════════════════════
              StickerCard(pal) {
                Text("ROBOTER-SPIELMODI", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Aktiv: ${state.activePlayMode}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.subInk)
                if (state.activePlayMode != "Kein Spielmodus aktiv") {
                  StickerButton(
                    text = "■ SPIEL STOPPEN",
                    pal = pal,
                    onClick = onStopPlayModes,
                    bg = pal.stop,
                    fg = Color.White,
                    fillWidth = true,
                    padV = 10.dp,
                    fontSizeSp = 12,
                    modifier = Modifier.testTag("spielen_stop_mode_button"),
                  )
                }
                Text("IM SITZEN (👀 KOPF · OHNE LAUFEN):", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.subInk)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "THEREMIN",
                    pal = pal,
                    onClick = {
                      if (state.operatingLevel == OperatingLevel.DIAGNOSTIC) onSetLevel(OperatingLevel.SEATED_COMPANION, false)
                      onBuiltinSkill("theremin")
                    },
                    bg = pal.accent3,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("spielen_mode_theremin"),
                    fillWidth = true,
                  )
                  StickerButton(
                    text = "FREUEN",
                    pal = pal,
                    onClick = { onBuiltinSkill("happy") },
                    bg = pal.accent1,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f),
                    fillWidth = true,
                  )
                }
                Text("AUF FREIEM BODEN (🐾 LAUFEN):", fontSize = 11.sp, fontWeight = FontWeight.Black, color = pal.subInk)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "LASER",
                    pal = pal,
                    onClick = { requestWalkingOrRun { onBuiltinSkill("laser") } },
                    bg = pal.accent2,
                    fg = Color.White,
                    modifier = Modifier.weight(1f).testTag("spielen_mode_laser"),
                    fillWidth = true,
                  )
                  StickerButton(
                    text = "FUSSBALL",
                    pal = pal,
                    onClick = { requestWalkingOrRun { onBuiltinSkill("soccer") } },
                    bg = pal.accent4,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("spielen_mode_soccer"),
                    fillWidth = true,
                  )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "FUSSBALL AUTO",
                    pal = pal,
                    onClick = { requestWalkingOrRun { onBuiltinSkill("soccer_auto") } },
                    bg = pal.accent1,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f),
                    fillWidth = true,
                  )
                  StickerButton(
                    text = "ERKUNDEN",
                    pal = pal,
                    onClick = { requestWalkingOrRun { onBuiltinSkill("autonomous") } },
                    bg = pal.mint,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("spielen_mode_explore"),
                    fillWidth = true,
                  )
                }
              }

              StickerCard(pal) {
                Text("GEDÄCHTNIS- & RATESPIELE", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Kurze Spiele für zwischendurch – funktionieren auch offline.", fontSize = 12.sp, color = pal.subInk)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "1 · WAS FEHLT?",
                    pal = pal,
                    onClick = { missingStarted = true; onGameAction("missing_start") },
                    bg = pal.accent4,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("spielen_game_missing"),
                    fillWidth = true,
                  )
                  if (missingStarted) {
                    StickerButton(
                      text = "PRÜFEN",
                      pal = pal,
                      onClick = { onGameAction("missing_eval") },
                      bg = pal.mint,
                      fg = pal.ink,
                      modifier = Modifier.weight(1f).testTag("spielen_game_missing_eval"),
                      fillWidth = true,
                    )
                  }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(text = "2 · HÄFERL", pal = pal, onClick = { onGameAction("mug_start") }, bg = pal.accent1, fg = pal.ink, modifier = Modifier.weight(1f).testTag("spielen_game_mug"), fillWidth = true)
                  StickerButton(text = "3 · MACH NACH", pal = pal, onClick = { onGameAction("copy_start") }, bg = pal.accent2, fg = Color.White, modifier = Modifier.weight(1f).testTag("spielen_game_copy"), fillWidth = true)
                }
                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                    .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                ) {
                  Text(state.gameOutput, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = pal.ink, modifier = Modifier.testTag("spielen_game_output"))
                }
              }

              // v4.0 Experimental Speech-and-Play & Bambu Lab A1 3D-Printed Play Tokens Card
              StickerCard(pal, modifier = Modifier.testTag("spielen_speech_play_card")) {
                Text(
                  "🗣 SPRACHSPIELE & 3D-SPIELZEUG (BAMBU LAB A1)",
                  fontWeight = FontWeight.Black,
                  fontSize = 14.sp,
                  color = pal.ink,
                )
                Text(
                  i18n.tFor(lang, "speech_play.subtitle"),
                  fontSize = 12.sp,
                  color = pal.subInk,
                )
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  val speechPlayChips = listOf(
                    SpeechPlayActivity.VOCAB_EXPLORER to i18n.tFor(lang, "speech_play.game_vocab"),
                    SpeechPlayActivity.VERBAL_INSTRUCTIONS to i18n.tFor(lang, "speech_play.game_follow_instruction"),
                    SpeechPlayActivity.STORY_STARTER to i18n.tFor(lang, "speech_play.game_story"),
                    SpeechPlayActivity.MEMORY_3D to i18n.tFor(lang, "speech_play.game_memory_3d"),
                  )
                  speechPlayChips.forEach { (act, label) ->
                    HighContrastChip(
                      selected = state.speechPlayActivity == act,
                      label = label,
                      pal = pal,
                      modifier = Modifier.testTag("speech_play_${act.name}"),
                    ) {
                      onStartSpeechPlay(act)
                    }
                  }
                }
                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                    .border(2.dp, pal.ink, RoundedCornerShape(8.dp))
                    .padding(10.dp),
                ) {
                  Text(
                    text = state.speechPlayPrompt.ifBlank {
                      "Tippe oben auf eine Aktivität, um eine freundliche Sprachspiel-Karte zu ziehen!"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = pal.ink,
                    modifier = Modifier.testTag("speech_play_prompt"),
                  )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "NÄCHSTE KARTE",
                    pal = pal,
                    onClick = onNextSpeechPlayPrompt,
                    bg = pal.primary,
                    fg = pal.primaryFg,
                    modifier = Modifier.weight(1f).testTag("speech_play_next_btn"),
                    fillWidth = true,
                    fontSizeSp = 11,
                  )
                  StickerButton(
                    text = "BRAV! (NICKEN)",
                    pal = pal,
                    onClick = onPraiseSpeechPlay,
                    bg = pal.mint,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("speech_play_praise_btn"),
                    fillWidth = true,
                    fontSizeSp = 11,
                  )
                }
                Text(
                  "3D-DRUCK-SPIELSTEINE (45 mm · BAMBU LAB A1):",
                  fontSize = 10.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.subInk,
                )
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                  listOf("🔴 Würfel", "🔵 Becher", "🟡 Stern", "🟢 Ring").forEach { badge ->
                    Box(
                      modifier = Modifier
                        .background(pal.bg, RoundedCornerShape(8.dp))
                        .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                      Text(badge, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = pal.ink)
                    }
                  }
                }
                Text(
                  text = "ℹ ${state.speechPlayDisclaimer.ifBlank { i18n.tFor(lang, "speech_play.disclaimer") }}",
                  fontSize = 10.sp,
                  fontWeight = FontWeight.SemiBold,
                  color = pal.subInk,
                )
              }
            }

            4 -> {
              // ══════════════════════════════════════════════════════════════
              // TAB 5: MERKEN — Plain German People, German Trick Chips & Objects
              // ══════════════════════════════════════════════════════════════
              StickerCard(pal) {
                Text("VERTRAUTE MENSCHEN", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Erkennt bekannte Gesichter 100 % lokal. Rohfotos werden sofort gelöscht.", fontSize = 12.sp, color = pal.subInk)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  HighContrastChip(
                    selected = state.personRecognitionEnabled,
                    label = "Erkennung an",
                    pal = pal,
                    modifier = Modifier.testTag("merken_toggle_person_rec"),
                  ) { onToggleSensor("personRec") }
                  HighContrastChip(
                    selected = state.guestMode,
                    label = "Gastmodus",
                    pal = pal,
                    modifier = Modifier.testTag("merken_toggle_guest"),
                  ) { onToggleSensor("guest") }
                }
                if (state.persons.isNotEmpty()) {
                  FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.persons.map { it.displayName }.distinct().forEach { n ->
                      HighContrastChip(selected = personName == n, label = n, pal = pal) { personName = n }
                    }
                  }
                }
                HighContrastField(value = personName, onValueChange = { personName = it }, label = "Name", pal = pal, modifier = Modifier.fillMaxWidth().testTag("merken_name_input"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Checkbox(
                    checked = personConsent,
                    onCheckedChange = { personConsent = it },
                    colors = cbColors,
                    modifier = Modifier.testTag("merken_consent_checkbox"),
                  )
                  Text("Einwilligung von ${personName.ifBlank { "Person" }} liegt vor", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pal.ink)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "+ FOTOS LERNEN",
                    pal = pal,
                    onClick = { trainPhotosPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    bg = pal.primary,
                    fg = pal.primaryFg,
                    modifier = Modifier.weight(1f),
                    fillWidth = true,
                    fontSizeSp = 12,
                  )
                  StickerButton(
                    text = "FOTO PRÜFEN",
                    pal = pal,
                    onClick = { testPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    bg = pal.accent1,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f),
                    fillWidth = true,
                    fontSizeSp = 12,
                  )
                }
                Text(state.faceTrainingStatus, fontSize = 12.sp, color = pal.subInk)
                state.persons.forEach { p ->
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("★ ${p.displayName} (${p.vectorsCount} Ansichten · lokal)", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = pal.ink)
                    StickerButton(text = "✕", pal = pal, onClick = { onDeletePerson(p.id) }, padV = 5.dp, padH = 10.dp)
                  }
                }
              }

              // v4.0 Episodic Memory Timeline (Strictly Grounded — Zero Hallucination)
              StickerCard(pal, modifier = Modifier.testTag("merken_episodic_card")) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Text(
                    "📖 GEMEINSAME ERLEBNISSE",
                    fontWeight = FontWeight.Black,
                    fontSize = 14.sp,
                    color = pal.ink,
                    modifier = Modifier.weight(1f),
                  )
                  Box(
                    modifier = Modifier
                      .background(pal.mint, RoundedCornerShape(6.dp))
                      .border(1.5.dp, pal.ink, RoundedCornerShape(6.dp))
                      .padding(horizontal = 7.dp, vertical = 3.dp),
                  ) {
                    Text("🛡 Ohne Erfinden", fontSize = 10.sp, fontWeight = FontWeight.Black, color = pal.ink)
                  }
                }
                Text(
                  "Episodisches Gedächtnis – nur echte, lokal gespeicherte Notizen fließen in Gespräche ein.",
                  fontSize = 12.sp,
                  color = pal.subInk,
                )
                HighContrastField(
                  value = episodeNoteInput,
                  onValueChange = { episodeNoteInput = it },
                  label = "Kurze Erinnerung (z. B. Heute Tee getrunken)",
                  pal = pal,
                  modifier = Modifier.fillMaxWidth().testTag("merken_episode_input"),
                )
                StickerButton(
                  text = "ERINNERUNG SPEICHERN",
                  pal = pal,
                  onClick = {
                    if (episodeNoteInput.isNotBlank()) {
                      onAddEpisodicMemory(episodeNoteInput, personName, "")
                      episodeNoteInput = ""
                    }
                  },
                  bg = pal.primary,
                  fg = pal.primaryFg,
                  fillWidth = true,
                  modifier = Modifier.testTag("merken_episode_save_btn"),
                )
                if (state.episodes.isEmpty()) {
                  Text(
                    i18n.tFor(lang, "episodic.empty"),
                    fontSize = 12.sp,
                    color = pal.subInk,
                  )
                } else {
                  val epFmt = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }
                  state.episodes.forEach { ep ->
                    val dateStr = epFmt.format(Instant.ofEpochMilli(ep.timestampMs).atZone(ZoneId.systemDefault()))
                    Row(
                      modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFFFDFBF7), RoundedCornerShape(8.dp))
                        .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                      horizontalArrangement = Arrangement.SpaceBetween,
                      verticalAlignment = Alignment.CenterVertically,
                    ) {
                      Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(dateStr, fontSize = 10.sp, fontWeight = FontWeight.Black, color = pal.subInk)
                        Text(ep.summary, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = pal.ink)
                      }
                      Spacer(Modifier.width(6.dp))
                      StickerButton(
                        text = "✕",
                        pal = pal,
                        onClick = { onDeleteEpisodicMemory(ep.id) },
                        padV = 5.dp,
                        padH = 10.dp,
                      )
                    }
                  }
                }
              }

              var rPhrase by remember { mutableStateOf("Professor") }
              StickerCard(pal) {
                Text("TRICKS & SPRACHBEFEHLE", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Tippe bis zu 3 Aktionen an – sag dein Stichwort und die Ente macht es nach.", fontSize = 12.sp, color = pal.subInk)
                Box(
                  modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(pal.accent3.copy(alpha = 0.25f), RoundedCornerShape(8.dp))
                    .border(1.5.dp, pal.ink, RoundedCornerShape(8.dp))
                    .clickable { selectedTab = 2 }
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                ) {
                  Text(
                    "✨ Tipp: Für mehrstufige Abläufe → Tab SKILLS → Eigene",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = pal.ink,
                  )
                }
                HighContrastField(value = rPhrase, onValueChange = { rPhrase = it }, label = "Stichwort (z. B. Professor)", pal = pal, modifier = Modifier.fillMaxWidth().testTag("merken_trick_phrase_input"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  GERMAN_TRICK_ACTIONS.forEach { (code, labelDe) ->
                    val isSel = selectedTrickActions.contains(code)
                    HighContrastChip(
                      selected = isSel,
                      label = labelDe,
                      pal = pal,
                      modifier = Modifier.testTag("merken_action_chip_$code"),
                    ) {
                      if (isSel) {
                        selectedTrickActions.remove(code)
                      } else if (selectedTrickActions.size < 3) {
                        selectedTrickActions.add(code)
                      }
                    }
                  }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "VORSCHAU",
                    pal = pal,
                    onClick = { onProposeRoutine(rPhrase, selectedTrickActions.joinToString(",")) },
                    bg = pal.primary,
                    fg = pal.primaryFg,
                    modifier = Modifier.weight(1f).testTag("merken_trick_preview_button"),
                    fillWidth = true,
                  )
                  StickerButton(
                    text = "✓ „GENAU SO“",
                    pal = pal,
                    onClick = { onUtterance("Genau so") },
                    bg = if (state.pendingRoutineText != null) pal.mint else pal.surface,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("merken_trick_confirm_button"),
                    fillWidth = true,
                  )
                }
                state.pendingRoutineText?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = pal.ink) }
                state.routines.forEach { r ->
                  val prettyActs = r.actions.joinToString(", ") { actionCodeToGerman(it) }
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("${r.triggerPhrase} → $prettyActs", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pal.ink, modifier = Modifier.weight(1f))
                    StickerButton(text = "✕", pal = pal, onClick = { onDeleteRoutine(r.id) }, padV = 5.dp, padH = 10.dp)
                  }
                }
              }

              StickerCard(pal) {
                Text("PERSÖNLICHE DINGE", fontWeight = FontWeight.Black, fontSize = 14.sp, color = pal.ink)
                Text("Speichert Lieblingsdinge & Plätze lokal im Gedächtnis.", fontSize = 12.sp, color = pal.subInk)
                HighContrastField(value = objLabel, onValueChange = { objLabel = it }, label = "Bezeichnung", pal = pal, modifier = Modifier.fillMaxWidth().testTag("merken_object_input"))
                StickerButton(
                  text = "OBJEKT MERKEN",
                  pal = pal,
                  onClick = { onLearnObject(objLabel) },
                  bg = pal.accent4,
                  fg = pal.ink,
                  fillWidth = true,
                  modifier = Modifier.testTag("merken_object_save_button"),
                )
                Text(
                  "👁 OFFLINE-OBJEKTERKENNUNG (< 15 ms · ${state.visualObjectProfilesCount} Profil(e))",
                  fontSize = 11.sp,
                  fontWeight = FontWeight.Black,
                  color = pal.subInk,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  StickerButton(
                    text = "📷 FOTO LERNEN",
                    pal = pal,
                    onClick = { visualObjLearnPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    bg = pal.accent1,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("merken_visual_learn_btn"),
                    fillWidth = true,
                    fontSizeSp = 11,
                  )
                  StickerButton(
                    text = "👁 ERKENNEN",
                    pal = pal,
                    onClick = { visualObjRecognizePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    bg = pal.mint,
                    fg = pal.ink,
                    modifier = Modifier.weight(1f).testTag("merken_visual_recognize_btn"),
                    fillWidth = true,
                    fontSizeSp = 11,
                  )
                }
                if (state.visualObjectStatus.isNotBlank()) {
                  Text(state.visualObjectStatus, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pal.subInk)
                }
                state.objects.forEach { o ->
                  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("☕ ${o.label} (${o.category})", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pal.ink, modifier = Modifier.weight(1f))
                    StickerButton(text = "✕", pal = pal, onClick = { onDeleteObject(o.id) }, padV = 5.dp, padH = 10.dp)
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  // In-window crisp Memphis/Sketchbook overlays (zero multi-window flicker or insets bugs!)
  if (volumeOverlayOpen) {
    VolumeOverlayDialog(
      state = state,
      pal = pal,
      onSetVolume = onSetVolume,
      onToggleSpeech = { onToggleSensor("speech") },
      onToggleHandsFree = onToggleHandsFree,
      onTestDuckSpeaker = onTestDuckSpeaker,
      onOpenAudioSettings = {
        volumeOverlayOpen = false
        openSettingsSection("audio")
      },
      onDismiss = { volumeOverlayOpen = false },
    )
  }

  if (walkConfirmOpen) {
    WalkSafetyConfirmDialog(
      pal = pal,
      onAccept = {
        walkConfirmOpen = false
        onConfirmWalking()
        val after = pendingAfterWalkConfirm
        pendingAfterWalkConfirm = null
        after?.invoke()
      },
      onCancel = {
        walkConfirmOpen = false
        pendingAfterWalkConfirm = null
      },
    )
  }

  // v2.0 + v3.1 6-Step Interactive Onboarding Tutorial Overlay (starts with Step 0 Language Picker!)
  if (!state.onboardingCompleted) {
    val activeAudioLbl = if (state.routing.useRealtimeVoiceWhenAvailable && state.routing.voiceLiveModel != null) {
      state.routing.voiceLiveModel.displayName
    } else {
      state.routing.chatModel.displayName
    }
    OnboardingTutorialOverlay(
      uiTheme = state.uiTheme,
      i18n = i18n,
      language = lang,
      onSelectLanguage = onSelectLanguage,
      discoveredDucks = state.discoveredDucks,
      isScanningLan = state.isScanningLan,
      hasSetupCode = state.hasSetupCode,
      setupCodeRobotId = state.setupCodeRobotId,
      robotIp = state.robotIp,
      audioBridgeReachable = state.audioBridgeReachable == true,
      selectedModelLabel = "$activeAudioLbl · 👁 ${state.routing.visionModel.displayName}",
      installedLocalModelsCount = state.localModelStates.count { it.installed },
      onScanLan = onScanLan,
      onSelectDuck = onSelectDiscoveredDuck,
      onOpenQrScanner = { qrScannerOpen = true },
      onOpenModelSetup = {
        onCompleteOnboarding()
        openSettingsSection("ai")
      },
      onOpenLocalModelDownloader = {
        onCompleteOnboarding()
        openSettingsSection("ai")
      },
      onOpenCloudModelSetup = {
        onCompleteOnboarding()
        openSettingsSection("ai")
      },
      onOpenAudioWizard = { audioWizardOpen = true },
      onFinish = onCompleteOnboarding,
      onSkip = onCompleteOnboarding,
    )
  }

  // Hoisted root-centered Skill Detail Overlay (always visible even when scrolled down!)
  hoistedSkillDetailItem?.let { selected ->
    val liveItem = state.catalogItems.firstOrNull { it.repoId == selected.repoId } ?: selected
    val installedRecord = state.installedSkills.firstOrNull {
      it.repoId == liveItem.repoId || it.name.equals(liveItem.name, ignoreCase = true)
    }
    SkillDetailOverlayModal(
      uiTheme = state.uiTheme,
      item = liveItem,
      installedRecord = installedRecord,
      communityOptIn = state.communitySkillsOptIn,
      installProgress = state.skillInstallProgress,
      liveDuckConnected = state.liveDuckConnected,
      currentPosture = state.posture,
      onDismiss = { hoistedSkillDetailItem = null },
      onToggleCommunityOptIn = onToggleCommunityOptIn,
      onInstallSkill = onInstallHubSkill,
      onUninstallSkill = onUninstallSkill,
      onExecuteSkill = onExecuteSkill,
      onOpenControllerConfigForSkill = {
        hoistedSkillDetailItem = null
        selectedTab = 1
        steuernSubTab = 2
      },
    )
  }

  // Hoisted root-centered Robot Setting Info Overlay
  hoistedSettingInfoEntry?.let { entry ->
    RobotSettingInfoOverlay(
      uiTheme = state.uiTheme,
      entry = entry,
      buildRobotctlCommand = buildRobotctlCommand,
      onDismiss = { hoistedSettingInfoEntry = null },
    )
  }

  // Hoisted root-centered Robot Setting Safety Confirm Overlay
  hoistedSettingSafetyConfirm?.let { (entry, pendingVal) ->
    RobotSettingSafetyConfirmOverlay(
      uiTheme = state.uiTheme,
      entry = entry,
      onAccept = {
        onApplyRobotSetting(entry.def.key, pendingVal, true)
        hoistedSettingSafetyConfirm = null
      },
      onDismiss = { hoistedSettingSafetyConfirm = null },
    )
  }

  // v2.0 100% Offline CameraX + ML Kit Setup-QR Scanner Overlay
  if (qrScannerOpen) {
    QrSetupScannerOverlay(
      uiTheme = state.uiTheme,
      onCodeScanned = { parsed ->
        qrScannerOpen = false
        onQrCodeScanned(parsed)
      },
      onDismiss = { qrScannerOpen = false },
    )
  }

  // v4.0.1 Zero-Typing 1-Click SSH Audio-Bridge Wizard Overlay
  if (audioWizardOpen) {
    AudioBridgeWizardOverlay(
      robotIp = state.robotIp,
      uiTheme = state.uiTheme,
      installer = sshInstaller,
      creds = credentialStore,
      bridgeAlreadyRunning = state.audioBridgeReachable == true,
      onBridgeStatusChanged = onAudioBridgeStatusChanged,
      onTestDuckSpeaker = onTestDuckSpeaker,
      onDismiss = { audioWizardOpen = false },
    )
  }
  }
}
