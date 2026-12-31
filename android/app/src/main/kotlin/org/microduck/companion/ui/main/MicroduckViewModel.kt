package org.microduck.companion.ui.main

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import org.microduck.companion.BuildConfig
import org.microduck.companion.core.AttentionMode
import org.microduck.companion.core.CachedLiteRtModel
import org.microduck.companion.core.CloudApiClient
import org.microduck.companion.core.ConnectionPhase
import org.microduck.companion.core.ConnectionSupervisorState
import org.microduck.companion.core.ConnectionTestResult
import org.microduck.companion.core.ControlPriority
import org.microduck.companion.core.ControlPriorityArbiter
import org.microduck.companion.core.ControllerConfigManager
import org.microduck.companion.core.ControllerDpadMode
import org.microduck.companion.core.ControllerProfile
import org.microduck.companion.core.ControllerSpecCatalog
import org.microduck.companion.core.CustomModelStore
import org.microduck.companion.core.CustomTrickSequence
import org.microduck.companion.core.DiscoveredDuck
import org.microduck.companion.core.DiscoveredModel
import org.microduck.companion.core.DuckGames
import org.microduck.companion.core.DuckLanAudioClient
import org.microduck.companion.core.DuckLanDiscovery
import org.microduck.companion.core.DuckNoiseAudioClient
import org.microduck.companion.core.EpisodicMemory
import org.microduck.companion.core.FaceGazeConfig
import org.microduck.companion.core.HuggingFaceSkillCatalog
import org.microduck.companion.core.HybridLiveAudioIo
import org.microduck.companion.core.I18n
import org.microduck.companion.core.InputSource
import org.microduck.companion.core.InstallProgress
import org.microduck.companion.core.InstalledSkillRecord
import org.microduck.companion.core.Intent
import org.microduck.companion.core.KeystoreCredentialStore
import org.microduck.companion.core.LearnedObject
import org.microduck.companion.core.LearnedRoutine
import org.microduck.companion.core.LiteRtLmRunner
import org.microduck.companion.core.LiveProvider
import org.microduck.companion.core.LiveRealtimeAudioClient
import org.microduck.companion.core.LiveSessionListener
import org.microduck.companion.core.LiveToolCall
import org.microduck.companion.core.LiveVisionBridgeMode
import org.microduck.companion.core.LocalFaceRecognizer
import org.microduck.companion.core.LocalModelCatalog
import org.microduck.companion.core.LocalModelDownloader
import org.microduck.companion.core.LocalModelKind
import org.microduck.companion.core.ModelDownloadState
import org.microduck.companion.core.MicroduckForegroundService
import org.microduck.companion.core.MicroduckMemoryDb
import org.microduck.companion.core.ModalityRoutingConfig
import org.microduck.companion.core.ModelCatalog
import org.microduck.companion.core.ModelProfile
import org.microduck.companion.core.ModelSelectionRef
import org.microduck.companion.core.NativeFollowTelemetry
import org.microduck.companion.core.NativeFollowTelemetryParser
import org.microduck.companion.core.OfflineGermanStt
import org.microduck.companion.core.OfflineGermanTts
import org.microduck.companion.core.OperatingLevel
import org.microduck.companion.core.PadButtonBinding
import org.microduck.companion.core.ParsedSetupCode
import org.microduck.companion.core.PersonProfile
import org.microduck.companion.core.PetStateMachine
import org.microduck.companion.core.PetStateSnapshot
import org.microduck.companion.core.PolicyManifest
import org.microduck.companion.core.PollenMediaLoopbackProxy
import org.microduck.companion.core.PollenProtocol
import org.microduck.companion.core.PollenSetupCodeParser
import org.microduck.companion.core.PollenWifiLaneClient
import org.microduck.companion.core.PollenWifiRpcAdapter
import org.microduck.companion.core.PortDiagnosticReport
import org.microduck.companion.core.Posture
import org.microduck.companion.core.ProactiveAction
import org.microduck.companion.core.ProactiveActionKind
import org.microduck.companion.core.ProviderConfig
import org.microduck.companion.core.ProviderKind
import org.microduck.companion.core.ProviderPrefsStore
import org.microduck.companion.core.ProviderRegistryClient
import org.microduck.companion.core.RobotCapabilitiesSnapshot
import org.microduck.companion.core.RobotCapabilityDiscovery
import org.microduck.companion.core.RobotSettingEntry
import org.microduck.companion.core.RobotSettingsRepository
import org.microduck.companion.core.RobotTelemetry
import org.microduck.companion.core.SafetyGatekeeper
import org.microduck.companion.core.SafetyParser
import org.microduck.companion.core.SavedDuckProfile
import org.microduck.companion.core.SavedDuckRegistry
import org.microduck.companion.core.SimulatorDuckTransport
import org.microduck.companion.core.SkillCatalogItem
import org.microduck.companion.core.SkillOrigin
import org.microduck.companion.core.SkillRegistryStore
import org.microduck.companion.core.SkillSecurityValidator
import org.microduck.companion.core.SmoothFaceGazeController
import org.microduck.companion.core.SpeechPlayActivity
import org.microduck.companion.core.SpeechPlayEngine
import org.microduck.companion.core.SshAudioBridgeInstaller
import org.microduck.companion.core.SupportedLanguage
import org.microduck.companion.core.TrackingOverlayState
import org.microduck.companion.core.VisualSequenceEditorStore
import org.microduck.companion.core.detectDefaultLanguage
import org.microduck.companion.ui.main.coordinators.ProactiveTickContext
import org.microduck.companion.ui.main.coordinators.V4LivingCompanionCoordinator
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class MicroduckUiState(
  val simulated: Boolean = true,
  val liveDuckConnected: Boolean = false,
  val liveDuckStatus: String = "Noch nicht verbunden (Simulation aktiv)",
  val robotName: String = "",
  val robotSerial: String = "",
  val robotIp: String = "",
  val hasSetupCode: Boolean = false,
  val setupCodeRobotId: String = "",
  val gatewayReachable: Boolean? = null,
  val wifiLaneReachable: Boolean? = null,
  val audioBridgeReachable: Boolean? = null,
  val posture: Posture = Posture.SITTING,
  val batteryPct: Int = 86,
  val motorTempC: Float? = null,
  val mediaWsUrl: String? = null,
  val mediaConnected: Boolean = false,
  val operatingLevel: OperatingLevel = if (BuildConfig.DEFAULT_WALK_MODE) OperatingLevel.SUPERVISED_PLAY else OperatingLevel.DIAGNOSTIC,
  val floorAndGamepadConfirmed: Boolean = BuildConfig.DEFAULT_WALK_MODE,
  val hostOwnsControl: Boolean = true,
  val hostStatus: String = "Aktiv (Smartphone)",
  val language: SupportedLanguage = SupportedLanguage.DE,
  val micEnabled: Boolean = true,
  val cameraEnabled: Boolean = true,
  val speechEnabled: Boolean = true,
  val cameraCovered: Boolean = false,
  val personRecognitionEnabled: Boolean = true,
  val recognizedPersonName: String = "",
  val guestMode: Boolean = false,
  val allowCloud: Boolean = false,
  val devMode: Boolean = false,
  val uiTheme: String = "memphis", // "memphis" (Option C default) | "sketchbook" (Option B)
  val petState: PetStateSnapshot = PetStateMachine().snapshot(),
  val lastDecision: String = "Bewegung, Gesichtserkennung & Enten-Audio als Standard aktiv.",
  val lastReply: String = "Bereit – ich höre, sehe und darf mich bewegen!",
  val diagnosticClicks: Int = 0,
  val modelProfiles: List<ModelProfile> = ModelCatalog.defaults,
  val selectedModelId: String = ModelCatalog.defaults.first().id,
  val cachedLiteRtModels: List<CachedLiteRtModel> = emptyList(),
  val activeLiteRtModelName: String? = null,
  val liteRtStatus: String = "LiteRT-LM 0.21.0 bereit – wähle eine .litertlm-Datei (Gemma 4 E4B/E2B)",
  val localModelStates: List<ModelDownloadState> = LocalModelCatalog.models.map { m ->
    ModelDownloadState(
      modelId = m.id,
      installed = false,
      installedBytes = 0L,
      downloading = false,
      downloadedBytes = 0L,
      totalBytes = m.expectedBytes,
      progressPct = 0,
      speedMbPerSec = 0f,
      statusMessage = "Nicht heruntergeladen (${LocalModelCatalog.formatSizeDe(m.expectedBytes)})",
    )
  },
  val geminiKeyMasked: String = "",
  val openaiKeyMasked: String = "",
  val ttsProbeStatus: String = "Offline-Stimme noch nicht geprüft.",
  // Live Realtime Audio (Cloud opt-in) & 100% Offline Local Voice Dialog
  val liveConnected: Boolean = false,
  val liveProvider: LiveProvider = LiveProvider.GEMINI_LIVE,
  val liveStatus: String = "Live-Audio inaktiv (Offline-Standard).",
  val liveUserTranscript: String = "",
  val liveModelTranscript: String = "",
  val localListening: Boolean = false,
  val localSpeaking: Boolean = false,
  val handsFreeDialog: Boolean = false,
  val localPartialStt: String = "",
  val duckAudioConnected: Boolean = false,
  val useDuckMic: Boolean = true,
  val useDuckSpeaker: Boolean = true,
  val duckVolumePct: Int = 75,
  val duckMicLevel: Float = 0f,
  val availableDeVoices: List<String> = emptyList(),
  val selectedDeVoice: String = "",
  // Local Face Photo Training
  val faceTrainingStatus: String = "Wähle 2–5 Fotos einer Person (100 % lokal, Rohfotos werden sofort verworfen).",
  val faceTestResult: String = "Noch kein Prüffoto getestet.",
  // Built-in Pollen Microduck skills, teleop & live camera status
  val activePlayMode: String = "Kein Spielmodus aktiv",
  val flashlightOn: Boolean = false,
  val cameraStreamStatus: String = "Warte auf Microduck-WLAN (mediad WebRTC · 9443). Offline-Objekterkennung per Foto ist schon aktiv!",
  val lastTeleopLine: String = "",
  val routines: List<LearnedRoutine> = emptyList(),
  val pendingRoutineText: String? = null,
  val objects: List<LearnedObject> = emptyList(),
  val persons: List<PersonProfile> = emptyList(),
  val gameOutput: String = "Wähle eines der drei Spiele.",
  val syncOutput: String = "",
  val offlineCardNotes: Map<String, String> = mapOf(
    "A02_Verbindung" to "noch nicht geprüft",
    "A04_Zahlendialog" to "noch nicht geprüft",
    "A09_Kamera" to "noch nicht geprüft",
    "A06_Sitz_beaufsichtigt" to "noch nicht geprüft",
  ),
  // v2.0 Open-Source Onboarding, LAN Discovery, Diagnostics & 8-Provider Split-Modality Hub
  val onboardingCompleted: Boolean = true,
  val discoveredDucks: List<DiscoveredDuck> = emptyList(),
  val isScanningLan: Boolean = false,
  val portDiagnostics: PortDiagnosticReport? = null,
  val routing: ModalityRoutingConfig = ModalityRoutingConfig(),
  val providerConfigs: Map<ProviderKind, ProviderConfig> = ProviderConfig.defaultsMap(),
  val apiKeysMasked: Map<ProviderKind, String> = emptyMap(),
  val discoveredModels: Map<ProviderKind, List<DiscoveredModel>> = emptyMap(),
  val connectionResults: Map<ProviderKind, ConnectionTestResult> = emptyMap(),
  val testingProvider: ProviderKind? = null,
  // v3.0 Modular Robotics Platform: Multi-Duck, Capabilities, Settings, Attention, Skill Hub, Controller & Sequences
  val savedDucks: List<SavedDuckProfile> = emptyList(),
  val activeDuckId: String = "default",
  val capabilities: RobotCapabilitiesSnapshot = RobotCapabilityDiscovery().simulatedSnapshot(),
  val robotSettings: List<RobotSettingEntry> = emptyList(),
  val expertSettingsMode: Boolean = false,
  val attentionMode: AttentionMode = AttentionMode.OFF,
  val trackingOverlay: TrackingOverlayState = TrackingOverlayState(),
  val faceGazeConfig: FaceGazeConfig = FaceGazeConfig(),
  val catalogItems: List<SkillCatalogItem> = emptyList(),
  val catalogLoading: Boolean = false,
  val catalogError: String? = null,
  val installedSkills: List<InstalledSkillRecord> = emptyList(),
  val favoriteSkills: Set<String> = emptySet(),
  val communitySkillsOptIn: Boolean = false,
  val skillInstallProgress: InstallProgress? = null,
  val customSequences: List<CustomTrickSequence> = emptyList(),
  val activeSequenceId: String? = null,
  val padBindings: List<PadButtonBinding> = ControllerSpecCatalog.bindableLogicalKeys.map { k ->
    PadButtonBinding(button = k, skill = ControllerSpecCatalog.defaultBindings[k] ?: "")
  },
  val controllerProfiles: List<ControllerProfile> = ControllerConfigManager.BUILT_IN_PROFILES,
  val activeDpadMode: ControllerDpadMode = ControllerDpadMode.MOVE,
  val isLiveDpadModeFromRobot: Boolean = false,
  // v4.0 Living Companion: Connection Supervisor, Pocket Mode, Proactive Pet, Episodic Memory, Visual Objects & Speech Play
  val connectionSupervisor: ConnectionSupervisorState = ConnectionSupervisorState(),
  val pocketModeActive: Boolean = false,
  val pocketStatusDe: String = "",
  val proactivePetEnabled: Boolean = false,
  val lastProactiveNote: String = "",
  val episodes: List<EpisodicMemory> = emptyList(),
  val visualObjectProfilesCount: Int = 0,
  val visualObjectStatus: String = "",
  val speechPlayActivity: SpeechPlayActivity? = null,
  val speechPlayPrompt: String = "",
  val speechPlayDisclaimer: String = "",
) {
  val activeProfile: ModelProfile
    get() = modelProfiles.firstOrNull { it.id == selectedModelId } ?: modelProfiles.first()
  val cloudActive: Boolean
    get() = ((activeProfile.isCloud || routing.usesAnyCloud) && allowCloud) || liveConnected
}

class MicroduckViewModel(app: Application) : AndroidViewModel(app) {
  private val uiPrefs = app.getSharedPreferences("microduck_ui_prefs", android.content.Context.MODE_PRIVATE)
  private val db = MicroduckMemoryDb(app, embeddingModelVersion = "sface-128d-v1")
  private val creds = KeystoreCredentialStore(app)
  val credentialStore: KeystoreCredentialStore get() = creds
  private val initialLanguage: SupportedLanguage = run {
    val saved = uiPrefs.getString("app_language", null)
    if (saved != null) {
      SupportedLanguage.fromCode(saved) ?: SupportedLanguage.DE
    } else if (uiPrefs.contains("operating_level") || uiPrefs.contains("ui_theme") || creds.hasSetupCode()) {
      SupportedLanguage.DE
    } else {
      detectDefaultLanguage()
    }
  }
  val i18n: I18n = I18n.fromAssets(app, initialLanguage)
  private val customModels = CustomModelStore(app)
  private val providerPrefs = ProviderPrefsStore(app)
  private val lanDiscovery = DuckLanDiscovery(app)
  val sshInstaller = SshAudioBridgeInstaller(app)
  private val tts = OfflineGermanTts(app)
  private val stt = OfflineGermanStt(app)
  private val liteRt = LiteRtLmRunner(app)
  private val modelDownloader = LocalModelDownloader(app)
  private val modelDownloadJobs = mutableMapOf<String, Job>()
  private val faceRec = LocalFaceRecognizer(app)
  private val safety = SafetyGatekeeper()
  private val pet = PetStateMachine()
  private val games = DuckGames()
  private val simTransport = SimulatorDuckTransport()
  private val wifiLane = PollenWifiLaneClient()
  private val wifiRpcAdapter = PollenWifiRpcAdapter(wifiLane)
  private val duckRegistry = SavedDuckRegistry(app)
  private val capabilityDiscovery = RobotCapabilityDiscovery()
  private val priorityArbiter = ControlPriorityArbiter()
  private val settingsRepo = RobotSettingsRepository(app)
  private val faceGazeController = SmoothFaceGazeController(arbiter = priorityArbiter)
  private val hfSkillCatalog = HuggingFaceSkillCatalog(app)
  private val skillRegistry = SkillRegistryStore(app)
  private val controllerConfig = ControllerConfigManager(app)
  private val sequenceStore = VisualSequenceEditorStore(app)
  private val mediaProxy = PollenMediaLoopbackProxy()
  private val duckAudio = DuckNoiseAudioClient()
  val webRtcController = DuckWebRtcController()
  private val liveClient = LiveRealtimeAudioClient(
    audioIo = HybridLiveAudioIo(
      duckAudio = duckAudio,
      useDuckMic = { _state.value.useDuckMic && _state.value.duckAudioConnected },
      useDuckSpeaker = { _state.value.useDuckSpeaker && _state.value.duckAudioConnected },
      onBeakOpen = { open ->
        if (webRtcController.isDataChannelOpen) {
          dispatchRpc("robot.mouth", mapOf("open" to open.toDouble()), continuousNotify = true)
        }
      },
    ),
  )

  private var telemetryJob: Job? = null
  private var beakTalkJob: Job? = null
  private var visualTaskJob: Job? = null
  private var faceGazeJob: Job? = null
  private var driveKeepAliveJob: Job? = null
  private var liveCmdDebounceJob: Job? = null
  private var liveVideoFeedJob: Job? = null
  private var attentionTrackingJob: Job? = null
  private var sequenceRunJob: Job? = null
  @Volatile private var lastNativeFollowTelemetry: NativeFollowTelemetry? = null
  private var liveUserTurnBuf: String = ""
  private var lastLiveCmdTriggered: String = ""
  private var lastLiveCmdAtMs: Long = 0L
  private var pendingVoiceVisionQuestion: String? = null
  @Volatile private var pendingFrameWaiter: CompletableDeferred<ByteArray?>? = null
  @Volatile private var liveTelemetry: RobotTelemetry = RobotTelemetry(isSimulated = false)
  @Volatile private var policyDriving: Boolean = false
  private var pendingRoutine: Triple<String, String, List<String>>? = null
  // Live tracked head pose (Pollen kinematics: head_pitch < 0 = BEAK UP, head_pitch > 0 = BEAK DOWN!)
  @Volatile private var curNeckPitch: Float = -0.15f
  @Volatile private var curHeadPitch: Float = -0.36f
  @Volatile private var curHeadYaw: Float = 0.0f
  @Volatile private var curHeadRoll: Float = 0.0f
  @Volatile private var driveWalkingStartMs: Long = 0L
  @Volatile private var lastRobotSoundMs: Long = 0L
  private var thinkingQuackToggle: Boolean = false

  private val _state = MutableStateFlow(
    run {
      val cached = liteRt.listCachedModels()
      val savedCode = PollenSetupCodeParser.parse(creds.loadSetupCode())
      val hasGeminiKey = creds.hasApiKey("gemini")
      val defaultLevel = if (BuildConfig.DEFAULT_WALK_MODE) OperatingLevel.SUPERVISED_PLAY else OperatingLevel.DIAGNOSTIC
      val savedLevelNum = uiPrefs.getInt("operating_level", defaultLevel.level)
      val initLevel = if (BuildConfig.DEFAULT_WALK_MODE) {
        OperatingLevel.entries.firstOrNull { it.level == savedLevelNum } ?: OperatingLevel.SUPERVISED_PLAY
      } else {
        OperatingLevel.DIAGNOSTIC
      }
      val initConfirmed = BuildConfig.DEFAULT_WALK_MODE && initLevel.level >= OperatingLevel.SUPERVISED_PLAY.level
      safety.setOperatingLevel(initLevel, floorConfirmed = initConfirmed, gamepadReady = initConfirmed)
      val initAllowCloud = if (uiPrefs.contains("allow_cloud")) {
        uiPrefs.getBoolean("allow_cloud", hasGeminiKey)
      } else {
        hasGeminiKey
      }
      val storedRouting = providerPrefs.loadRoutingConfig()
      val initRouting = if (hasGeminiKey && storedRouting.voiceLiveModel == null) {
        val geminiDefaultLive = ModelSelectionRef(
          provider = ProviderKind.GEMINI,
          modelId = "gemini-live-1",
          displayName = "Gemini Live 1",
        )
        val geminiDefaultChat = ModelSelectionRef(
          provider = ProviderKind.GEMINI,
          modelId = "gemini-helium",
          displayName = "Gemini Helium",
        )
        storedRouting.copy(
          voiceLiveModel = geminiDefaultLive,
          chatModel = if (storedRouting.chatModel.provider == ProviderKind.LOCAL) geminiDefaultChat else storedRouting.chatModel,
          visionModel = if (storedRouting.visionModel.provider == ProviderKind.LOCAL) geminiDefaultChat else storedRouting.visionModel,
          useRealtimeVoiceWhenAvailable = true,
        ).also { providerPrefs.saveRoutingConfig(it) }
      } else {
        storedRouting
      }
      val allProfiles = ModelCatalog.defaults + customModels.loadCustomModels()
      val defaultModelId = if (initAllowCloud && hasGeminiKey) {
        allProfiles.firstOrNull { it.id == "cloud-gemini-live-1" }?.id ?: allProfiles.first().id
      } else {
        allProfiles.first().id
      }
      MicroduckUiState(
        uiTheme = uiPrefs.getString("ui_theme", "memphis") ?: "memphis",
        language = initialLanguage,
        operatingLevel = initLevel,
        floorAndGamepadConfirmed = initConfirmed,
        allowCloud = initAllowCloud,
        selectedModelId = defaultModelId,
        liveProvider = LiveProvider.GEMINI_LIVE,
        liveStatus = if (initAllowCloud && hasGeminiKey) {
          "Gemini Live 1 (mittlere Preisklasse · Stimme, Kamera & Bewegung) bereit!"
        } else {
          "Live-Audio inaktiv (Offline-Standard)."
        },
        robotName = creds.loadRobotName(),
        robotIp = creds.loadRobotIp(),
        hasSetupCode = creds.hasSetupCode(),
        setupCodeRobotId = savedCode?.robotId ?: "",
        modelProfiles = allProfiles,
        cachedLiteRtModels = cached,
        activeLiteRtModelName = cached.firstOrNull()?.name,
        localModelStates = modelDownloader.inspectCatalog(),
        liteRtStatus = if (cached.isNotEmpty()) {
          "LiteRT-LM 0.21.0 bereit · Geladen: ${cached.first().name} (${cached.first().sizeMb} MiB)"
        } else {
          "LiteRT-LM 0.21.0 bereit · Noch keine .litertlm-Datei importiert"
        },
        geminiKeyMasked = creds.maskedApiKey("gemini"),
        openaiKeyMasked = creds.maskedApiKey("openai"),
        useDuckMic = uiPrefs.getBoolean("use_duck_mic", true),
        useDuckSpeaker = uiPrefs.getBoolean("use_duck_speaker", true),
        duckVolumePct = uiPrefs.getInt("duck_volume_pct", 80).coerceIn(0, 100),
        routines = db.listRoutines(),
        objects = db.listObjects(),
        persons = db.listPersons(),
        personRecognitionEnabled = uiPrefs.getBoolean("person_rec_enabled", true),
        petState = pet.snapshot(),
        onboardingCompleted = uiPrefs.getBoolean("onboarding_completed", false) || creds.hasSetupCode(),
        routing = initRouting,
        providerConfigs = providerPrefs.loadProviderConfigs(),
        apiKeysMasked = creds.allMaskedApiKeys().mapNotNull { (k, v) -> ProviderKind.fromCode(k)?.let { it to v } }.toMap(),
        discoveredModels = providerPrefs.loadCachedModels(),
        savedDucks = run {
          val existing = duckRegistry.listProfiles()
          if (existing.isEmpty() && creds.loadRobotIp().isNotBlank()) {
            val id = savedCode?.robotId?.ifBlank { "default" } ?: "default"
            duckRegistry.saveProfile(
              SavedDuckProfile(
                id = id,
                name = creds.loadRobotName().ifBlank { "Microduck" },
                ip = creds.loadRobotIp(),
                robotId = savedCode?.robotId ?: "",
              )
            )
            duckRegistry.setActiveDuckId(id)
            duckRegistry.listProfiles()
          } else {
            existing
          }
        },
        activeDuckId = duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default",
        capabilities = capabilityDiscovery.simulatedSnapshot(),
        robotSettings = settingsRepo.getEntries(duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default"),
        catalogItems = hfSkillCatalog.loadCachedCatalog(),
        installedSkills = skillRegistry.listInstalled(duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default"),
        favoriteSkills = skillRegistry.getFavorites(duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default"),
        communitySkillsOptIn = uiPrefs.getBoolean("community_skills_opt_in", false),
        customSequences = sequenceStore.listSequences(duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default"),
        controllerProfiles = controllerConfig.listProfiles(duckRegistry.getActiveDuckId() ?: savedCode?.robotId?.ifBlank { "default" } ?: "default"),
        connectionSupervisor = ConnectionSupervisorState(
          autoReconnectEnabled = uiPrefs.getBoolean("auto_reconnect_enabled", true),
        ),
        proactivePetEnabled = uiPrefs.getBoolean("proactive_pet_enabled", false),
        episodes = db.listEpisodes(),
        visualObjectProfilesCount = db.listObjectVisualVectors().size,
        speechPlayDisclaimer = SpeechPlayEngine.DISCLAIMERS[initialLanguage]
          ?: SpeechPlayEngine.DISCLAIMERS.getValue(SupportedLanguage.DE),
      )
    }
  )
  val state: StateFlow<MicroduckUiState> = _state.asStateFlow()

  private val v4Coordinator = V4LivingCompanionCoordinator(
    pet = pet,
    arbiter = priorityArbiter,
    onCancelMotionJobs = { cancelAllActiveMotionJobs() },
    onConnectionStateChanged = { supState ->
      _state.update { it.copy(connectionSupervisor = supState) }
    },
    onPocketStateChanged = { pocketState ->
      _state.update {
        it.copy(
          pocketModeActive = pocketState.active,
          pocketStatusDe = pocketState.statusDe,
        )
      }
    },
  )

  init {
    v4Coordinator.setAutoReconnect(_state.value.connectionSupervisor.autoReconnectEnabled)
    v4Coordinator.bindForegroundServiceCallbacks(
      onStopRobot = { sendStop() },
      onTogglePocket = { togglePocketMode() },
    )
    if (_state.value.proactivePetEnabled) {
      startProactivePetLoop()
    }
    duckAudio.volumeScale = (_state.value.duckVolumePct / 100f).coerceIn(0f, 1.25f)
    stt.setLanguage(initialLanguage.sttLocale)
    // Pre-initialize offline voice for active language and list installed voices
    viewModelScope.launch {
      tts.setLanguage(initialLanguage.ttsLocale)
      val savedVoice = uiPrefs.getString("tts_voice_name", null)
      if (tts.ensureReady(savedVoice)) {
        _state.update {
          it.copy(
            availableDeVoices = tts.listOfflineGermanVoices(),
            selectedDeVoice = tts.currentVoiceName(),
            ttsProbeStatus = "Aktive Stimme: ${tts.currentVoiceName()} (offline)",
          )
        }
      }
    }
    // Pre-extract & warm up SFace-128D ONNX face recognition model immediately in background!
    viewModelScope.launch(Dispatchers.IO) {
      val ok = faceRec.isSfaceReady()
      val nPersons = db.listPersons().size
      _state.update {
        it.copy(
          faceTrainingStatus = if (ok) {
            "SFace-128D lokal bereit · $nPersons vertraute Person(en) aktiv."
          } else {
            "Hinweis: SFace-128D Modell nicht gefunden – bitte Assets prüfen."
          },
        )
      }
    }
  }

  fun setLanguage(lang: SupportedLanguage) {
    uiPrefs.edit().putString("app_language", lang.code).apply()
    i18n.setLanguage(lang)
    stt.setLanguage(lang.sttLocale)
    viewModelScope.launch {
      tts.setLanguage(lang.ttsLocale)
    }
    _state.update {
      it.copy(
        language = lang,
        speechPlayDisclaimer = v4Coordinator.speechPlayDisclaimer(lang),
        lastDecision = i18n.t("settings.language_changed", "language" to lang.nativeName),
      )
    }
    if (_state.value.pocketModeActive || _state.value.liveConnected) {
      v4Coordinator.syncForegroundService(
        context = getApplication(),
        liveActive = _state.value.liveConnected,
        language = lang,
      )
    }
  }

  private fun checkMotionAllowed(
    requiredLevel: OperatingLevel,
    priority: ControlPriority,
    actionLabel: String,
  ): String? {
    if (!safety.activeHostOwner) {
      return "$actionLabel blockiert: Smartphone hat aktuell keine aktive Steuerung."
    }
    if (safety.operatingLevel.level < requiredLevel.level) {
      return "$actionLabel erfordert mindestens ${requiredLevel.labelDe}."
    }
    activeTelemetry().safetyBlockReason(System.currentTimeMillis())?.let { reason ->
      return "$actionLabel sicherheitsblockiert ($reason)."
    }
    if (!priorityArbiter.canAct(priority)) {
      return "$actionLabel blockiert: höhere Steuerungspriorität oder STOPP aktiv."
    }
    return null
  }

  private fun cancelAllActiveMotionJobs() {
    visualTaskJob?.cancel()
    visualTaskJob = null
    faceGazeJob?.cancel()
    faceGazeJob = null
    attentionTrackingJob?.cancel()
    attentionTrackingJob = null
    sequenceRunJob?.cancel()
    sequenceRunJob = null
    driveKeepAliveJob?.cancel()
    driveKeepAliveJob = null
    liveCmdDebounceJob?.cancel()
    liveCmdDebounceJob = null
    liveVideoFeedJob?.cancel()
    liveVideoFeedJob = null
    beakTalkJob?.cancel()
    beakTalkJob = null
    driveWalkingStartMs = 0L
    policyDriving = false
    faceGazeController.reset()
    pendingFrameWaiter?.complete(null)
    pendingFrameWaiter = null
    liveUserTurnBuf = ""
  }

  fun selectGermanVoice(voiceName: String) {
    viewModelScope.launch {
      if (tts.selectVoiceByName(voiceName)) {
        uiPrefs.edit().putString("tts_voice_name", voiceName).apply()
        _state.update {
          it.copy(
            selectedDeVoice = tts.currentVoiceName(),
            ttsProbeStatus = "Stimme gewählt: ${tts.currentVoiceName()}",
            lastDecision = "Hochdeutsche Stimme gewählt: ${tts.currentVoiceName()}",
          )
        }
        speakReplyWithBeak("Hallo! So klinge ich mit dieser hochdeutschen Stimme.")
      }
    }
  }

  fun previewGermanVoice() {
    speakReplyWithBeak("Hallo! Ich bin deine kleine Ente und spreche jetzt klar auf Hochdeutsch.")
  }

  private fun activeTelemetry(): RobotTelemetry =
    if (_state.value.liveDuckConnected) liveTelemetry else simTransport.getTelemetry()

  private fun dispatchRpc(
    method: String,
    params: Map<String, Any> = emptyMap(),
    continuousNotify: Boolean = false,
    surfaceErrors: Boolean = !continuousNotify,
    onResult: ((Boolean, String) -> Unit)? = null,
  ) {
    if (!_state.value.liveDuckConnected) {
      if (method == "robot.sound") lastRobotSoundMs = System.currentTimeMillis()
      simTransport.sendRpc(method, params)
      onResult?.invoke(true, "simuliert")
      return
    }
    val paramsJson = JSONObject()
    for ((k, v) in params) paramsJson.put(k, v)

    // Continuous teleop (move, head, mouth, look) prefers WebRTC control DataChannel,
    // with automatic fallback over authenticated Wi-Fi Lane (9444) for discrete calls if DataChannel is still opening!
    val dataChannelOnly = continuousNotify || method in setOf("robot.move", "robot.head", "robot.mouth", "robot.look", "robot.stop")
    if (dataChannelOnly) {
      val msg = JSONObject().apply {
        put("jsonrpc", "2.0")
        if (!continuousNotify) put("id", System.currentTimeMillis() % 100_000L + 100L)
        put("method", method)
        put("params", paramsJson)
      }
      val sent = webRtcController.sendControlLine(msg.toString())
      if (sent) {
        onResult?.invoke(true, "WebRTC control")
        return
      }
      // If DataChannel isn't open yet, try authenticated Wi-Fi Lane 9444 fallback for non-high-freq calls
      if (!continuousNotify || method == "robot.stop") {
        viewModelScope.launch {
          val res = wifiLane.call(method, paramsJson)
          if (res.isSuccess) {
            onResult?.invoke(true, "Wi-Fi Lane 9444 fallback")
          } else {
            val reason = "Steuerkanal noch nicht offen – tippe kurz auf ↻ KAMERA oder STEUERN."
            if (surfaceErrors) {
              _state.update {
                it.copy(
                  lastDecision = "Hinweis ($method): $reason",
                  lastReply = "Hinweis ($method): $reason",
                )
              }
            }
            onResult?.invoke(false, reason)
          }
        }
      } else {
        onResult?.invoke(false, "WebRTC DataChannel noch nicht offen")
      }
      return
    }

    // Discrete skills & queries travel over the authenticated Wi-Fi RPC Lane (9444)
    viewModelScope.launch {
      // Release ALSA PCM immediately before ANY robot.sound call so duck-audio-bridge never blocks robotd
      if (method == "robot.sound") {
        lastRobotSoundMs = System.currentTimeMillis()
        if (duckAudio.isConnected) {
          withContext(Dispatchers.IO) {
            duckAudio.endSpeakerStream()
            duckAudio.flushSpeaker()
          }
          delay(50L)
        }
      }
      val res = wifiLane.call(method, paramsJson)
      if (method == "robot.sound") {
        lastRobotSoundMs = System.currentTimeMillis()
      }
      if (res.isSuccess) {
        val body = res.getOrNull()
        if (body?.optBoolean("accepted", true) == false) {
          val reason = body.optString("reason").ifBlank {
            body.optString("message").ifBlank { "Von der Ente abgelehnt" }
          }
          if (surfaceErrors) {
            _state.update {
              it.copy(
                lastDecision = "Abgelehnt ($method): $reason",
                lastReply = "Ente lehnte ab ($method): $reason",
              )
            }
          }
          onResult?.invoke(false, reason)
        } else {
          onResult?.invoke(true, "Wi-Fi Lane 9444 OK")
        }
      } else {
        // Fallback to WebRTC control channel if open
        val fallbackMsg = JSONObject().apply {
          put("jsonrpc", "2.0")
          put("id", System.currentTimeMillis() % 100_000L + 200L)
          put("method", method)
          put("params", paramsJson)
        }
        val fb = webRtcController.sendControlLine(fallbackMsg.toString())
        if (fb) {
          onResult?.invoke(true, "WebRTC control fallback")
        } else {
          val errReason = res.exceptionOrNull()?.message ?: "RPC fehlgeschlagen"
          if (surfaceErrors) {
            _state.update {
              it.copy(
                lastDecision = "Fehler ($method): $errReason",
                lastReply = "Befehl fehlgeschlagen ($method): $errReason",
              )
            }
          }
          onResult?.invoke(false, errReason)
        }
      }
    }
  }

  private fun buildDuckSystemPrompt(): String {
    val snap = pet.snapshot()
    val objs = db.listObjects().take(8).joinToString(", ") { "${it.label} (${it.category})" }
    val people = db.listPersons().take(5).joinToString(", ") { it.displayName }
    val lvl = safety.operatingLevel
    val curRec = _state.value.recognizedPersonName
    return buildString {
      append("Du bist Microduck (${_state.value.robotName.ifBlank { "Microduck" }}), ein ruhiges, neugieriges, liebenswertes Roboter-Haustier. ")
      append("Antworte immer sehr kurz, ruhig und natürlich auf klarem Hochdeutsch (1 bis maximal 2 kurze Sätze). ")
      append("Sei zurückhaltend: Wenn du nur unklare Geräusche, Rauschen oder einzelne unverständliche Silben hörst, bleibe sehr kurz oder frag ruhig nach — rede niemals endlos drauflos. ")
      append("WICHTIG — DEINE ECHTEN ROBOTER-WERKZEUGE (TOOLS): ")
      append("Du steuerst einen echten physischen Roboter über die Werkzeuge duck_move, duck_posture, duck_head, duck_sound, duck_flashlight, duck_search_and_go, duck_recognize_person und duck_stop. ")
      append("Wann immer der Mensch dich bittet vorwärts/rückwärts zu gehen, dich zu drehen, aufzustehen, dich hinzusetzen, zu nicken, den Kopf zu bewegen, zu quaken, das Licht zu schalten, zu etwas hinzugehen ('Komm her', 'Geh zum Christbaum') oder ihn zu erkennen ('Erkennst du mich?', 'Wer bin ich?'), MUSST du IMMER das passende Werkzeug aufrufen! ")
      append("Behaupte NIEMALS, dass du dich bewegt hast oder jemanden erkannt hast, ohne das Werkzeug aufzurufen. ")
      append("Du empfängst Live-Kamerabilder aus deinen Enten-Augen — sage niemals, du hättest keine Kamera, sondern beschreibe direkt was du siehst. ")
      append("Aktuelle Sicherheitsstufe: ${lvl.labelDe}. ")
      append("Erfinde niemals gemeinsame Erlebnisse und gib niemals rohe Code- oder Shellbefehle aus. ")
      append("Innerer Zustand: Stimmung=${snap.mood.labelDe}, Neugier=${(snap.curiosity * 100).toInt()}%, ")
      append("Spieltrieb=${(snap.playfulness * 100).toInt()}%, Müdigkeit=${(snap.fatigue * 100).toInt()}%. ")
      if (curRec.isNotEmpty()) append("Aktuell über lokale Gesichtserkennung erkannte Person vor deiner Kamera: $curRec. ")
      if (people.isNotEmpty()) append("Bekannte Menschen: $people. ")
      if (objs.isNotEmpty()) append("Bekannte Gegenstände & Orte: $objs. ")
      append("\n")
      append(db.buildVerifiedEpisodicContext(limit = 6))
    }
  }

  fun toggleUiTheme() {
    val next = if (_state.value.uiTheme == "memphis") "sketchbook" else "memphis"
    uiPrefs.edit().putString("ui_theme", next).apply()
    _state.update { it.copy(uiTheme = next, lastDecision = "UI-Stil gewechselt: ${if (next == "memphis") "Memphis Synth-Pop (C)" else "Pop-Art Sketchbook (B)"}") }
  }

  fun onDiagnosticCheckClick() {
    _state.update { it.copy(diagnosticClicks = it.diagnosticClicks + 1) }
  }

  fun sendStop() {
    priorityArbiter.onEmergencyStop()
    v4Coordinator.cancelAutoReconnect()
    cancelAllActiveMotionJobs()
    stt.stopListening()
    stopSpokenReplyAndBeak()
    if (liveClient.isActive()) {
      liveClient.disconnect()
    }
    val dec = safety.evaluate(Intent.STOP, activeTelemetry())
    if (_state.value.liveDuckConnected) {
      // Zero velocity twist + robot.stop on WebRTC control channel AND halt/cancel over Lane 9444
      dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true, surfaceErrors = false)
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true, surfaceErrors = false)
      dispatchRpc("robot.stop", emptyMap(), continuousNotify = false, surfaceErrors = false)
      viewModelScope.launch {
        withContext(Dispatchers.IO) {
          if (duckAudio.isConnected) {
            duckAudio.stopMicCapture()
            duckAudio.endSpeakerStream()
            duckAudio.flushSpeaker()
          }
        }
        wifiLane.call("robot.enable", JSONObject().put("on", false).put("toggle", false))
      }
      dispatchRpc("robot.laserTrack", mapOf("active" to false), surfaceErrors = false)
      dispatchRpc("robot.soccer", mapOf("active" to false, "autonomous" to false), surfaceErrors = false)
      dispatchRpc("robot.autonomous", mapOf("active" to false), surfaceErrors = false)
      dispatchRpc("robot.theremin", mapOf("active" to false), surfaceErrors = false)
    } else {
      simTransport.sendRpc("robot.stop", emptyMap())
    }
    _state.update {
      it.copy(
        liveConnected = false,
        localListening = false,
        localSpeaking = false,
        handsFreeDialog = false,
        localPartialStt = "",
        activePlayMode = "Kein Spielmodus aktiv",
        attentionMode = AttentionMode.OFF,
        trackingOverlay = TrackingOverlayState(mode = AttentionMode.OFF, statusDe = "Aufmerksamkeit gestoppt (STOPP)."),
        activeSequenceId = null,
        liveStatus = "Sprach- und Live-Modus durch STOPP beendet.",
        lastDecision = "STOPP (Prioritätsweg, ohne LLM): ${dec.userMessageDe}",
        lastReply = dec.userMessageDe,
      )
    }
  }

  @JvmOverloads
  fun setDuckVolume(pct: Int, commitToRobot: Boolean = true) {
    val clamped = pct.coerceIn(0, 100)
    duckAudio.volumeScale = (clamped / 100f).coerceIn(0f, 1.25f)
    if (commitToRobot) {
      uiPrefs.edit().putInt("duck_volume_pct", clamped).apply()
    }
    _state.update {
      it.copy(
        duckVolumePct = clamped,
        lastDecision = "Lautstärke: $clamped %",
      )
    }
    if (commitToRobot && _state.value.liveDuckConnected) {
      viewModelScope.launch {
        wifiLane.call("robot.setVolume", JSONObject().put("volume", clamped))
      }
    }
    if (!_state.value.useDuckSpeaker || !_state.value.duckAudioConnected) {
      val am = getApplication<Application>().getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
      if (am != null) {
        val maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
        val target = ((clamped / 100f) * maxVol).toInt().coerceIn(0, maxVol)
        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, target, 0)
      }
    }
  }

  fun toggleAudioRoute(which: String) {
    val cur = _state.value
    when (which) {
      "mic" -> {
        val next = !cur.useDuckMic
        uiPrefs.edit().putBoolean("use_duck_mic", next).apply()
        _state.update {
          it.copy(
            useDuckMic = next,
            lastDecision = if (next) "Mikrofon gewählt: Enten-Mikro (9446)" else "Mikrofon gewählt: Handy-Mikro",
          )
        }
      }
      "speaker" -> {
        val next = !cur.useDuckSpeaker
        uiPrefs.edit().putBoolean("use_duck_speaker", next).apply()
        _state.update {
          it.copy(
            useDuckSpeaker = next,
            lastDecision = if (next) "Tonausgabe gewählt: Enten-Lautsprecher (9446)" else "Tonausgabe gewählt: Handy-Lautsprecher",
          )
        }
        if (next && cur.liveDuckConnected && !cur.duckAudioConnected) {
          reconnectDuckAudio()
        }
      }
    }
  }

  fun reconnectDuckAudio() {
    viewModelScope.launch {
      val ok = ensureDuckAudioConnected(allowStandalone = true)
      _state.update {
        it.copy(
          lastDecision = if (ok) {
            "Enten-Audio (Port 9446) verbunden – Ton & Mikro laufen über die Ente!"
          } else {
            "Enten-Audio (Port 9446) nicht erreichbar. Starte kurz den 1-Klick-Audio-Assistenten!"
          },
          lastReply = if (ok) "Enten-Lautsprecher & Mikro sind jetzt aktiv!" else "Enten-Audio (9446) läuft gerade nicht – starte kurz den Audio-Assistenten.",
        )
      }
    }
  }

  /**
   * 1-Tap Duck Speaker Test: connects Port 9446, plays a two-tone confirmation chime + spoken
   * German confirmation directly through the duck's speaker with live beak movement.
   */
  fun testDuckSpeaker() {
    viewModelScope.launch {
      val connected = ensureDuckAudioConnected(allowStandalone = true)
      if (!connected) {
        val hint = "Enten-Lautsprecher (Port 9446) ist nicht erreichbar. Bitte prüfe WLAN-IP & Setup-Code oder starte den 1-Klick-Audio-Assistenten."
        _state.update {
          it.copy(
            lastDecision = hint,
            lastReply = "Port 9446 nicht erreichbar – bitte zuerst den 1-Klick-Audio-Assistenten ausführen.",
          )
        }
        return@launch
      }

      uiPrefs.edit().putBoolean("use_duck_speaker", true).apply()
      _state.update {
        it.copy(
          useDuckSpeaker = true,
          localSpeaking = true,
          lastDecision = "🔊 Spiele Test-Ton auf dem Enten-Lautsprecher (9446) …",
        )
      }

      val sinceSound = System.currentTimeMillis() - lastRobotSoundMs
      if (sinceSound in 0L until 320L) {
        delay(320L - sinceSound)
      }

      val beakCallback: (Float) -> Unit = { open ->
        if (webRtcController.isDataChannelOpen) {
          dispatchRpc("robot.mouth", mapOf("open" to open.toDouble()), continuousNotify = true)
        }
      }

      var chimeOk = duckAudio.playTestChimeOnDuck(beakCallback)
      if (!chimeOk) {
        duckAudio.disconnect()
        if (ensureDuckAudioConnected(allowStandalone = true)) {
          chimeOk = duckAudio.playTestChimeOnDuck(beakCallback)
        }
      }

      var voiceOk = false
      if (chimeOk) {
        delay(80L)
        val (wav, _) = tts.synthesizeOfflineWav("Hallo, mein Lautsprecher funktioniert!")
        if (wav != null && wav.size > 44) {
          voiceOk = duckAudio.playWavOnDuckSpeaker(wav, beakCallback)
        }
      }

      if (webRtcController.isDataChannelOpen) {
        dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
      }

      _state.update {
        it.copy(
          localSpeaking = false,
          lastDecision = when {
            chimeOk && voiceOk -> "🔊 Test-Ton & Sprache erfolgreich über den Enten-Lautsprecher (9446) abgespielt!"
            chimeOk -> "🔊 Test-Signal auf der Ente abgespielt (Offline-TTS noch nicht bereit)."
            else -> "⚠ Test-Ton auf Enten-Lautsprecher fehlgeschlagen – prüfe Port 9446 oder starte den Audio-Assistenten."
          },
          lastReply = if (chimeOk) {
            "Hallo, mein Lautsprecher funktioniert!"
          } else {
            "Enten-Lautsprecher (9446) antwortet gerade nicht – bitte Audio-Assistenten prüfen."
          },
        )
      }
    }
  }

  private suspend fun ensureDuckAudioConnected(allowStandalone: Boolean = false): Boolean {
    if (duckAudio.isConnected) return true
    if (!allowStandalone && !_state.value.liveDuckConnected) return false
    val ip = _state.value.robotIp.trim()
    if (ip.isEmpty()) return false
    val parsed = PollenSetupCodeParser.parse(creds.loadSetupCode()) ?: return false
    val ok = duckAudio.connect(ip, parsed).isSuccess
    _state.update { it.copy(duckAudioConnected = ok, audioBridgeReachable = ok) }
    return ok
  }

  /**
   * Speaks the duck's reply aloud using the High German female offline voice:
   * - If the user selected `useDuckSpeaker` and 9446 is reachable -> streams 48 kHz PCM straight to the duck's OWN speaker
   *   while driving `robot.mouth` from the real PCM RMS envelope!
   * - Waits cleanly if `robot.sound` fired < 320 ms ago to avoid ALSA contention with robotd.
   * - Retries once after reconnecting Port 9446 before falling back to phone TTS.
   */
  private fun speakReplyWithBeak(replyText: String) {
    if (!_state.value.speechEnabled) return
    val clean = replyText
      .replace(Regex("\\*[^*]+\\*"), "")
      .replace(Regex("\\s+"), " ")
      .trim()
    if (clean.isEmpty()) return

    stopSpokenReplyAndBeak()
    val onSpeechFinished: () -> Unit = {
      stopLiveBeakTalkLoop()
      _state.update { it.copy(localSpeaking = false) }
      if (_state.value.handsFreeDialog && !_state.value.liveConnected) {
        viewModelScope.launch {
          delay(450L)
          if (_state.value.handsFreeDialog && !_state.value.localSpeaking && !_state.value.localListening) {
            startLocalVoiceListen()
          }
        }
      }
    }

    viewModelScope.launch {
      var duckSpeakerFailed = false
      if (_state.value.useDuckSpeaker && ensureDuckAudioConnected()) {
        val (wav, _) = tts.synthesizeOfflineWav(clean)
        if (wav != null && wav.size > 44) {
          val sinceSound = System.currentTimeMillis() - lastRobotSoundMs
          if (sinceSound in 0L until 320L) {
            delay(320L - sinceSound)
          }
          _state.update { it.copy(localSpeaking = true) }
          val beakCb: (Float) -> Unit = { open ->
            if (webRtcController.isDataChannelOpen) {
              dispatchRpc("robot.mouth", mapOf("open" to open.toDouble()), continuousNotify = true)
            }
          }
          var played = duckAudio.playWavOnDuckSpeaker(wav, beakCb)
          if (!played) {
            duckAudio.disconnect()
            if (ensureDuckAudioConnected()) {
              played = duckAudio.playWavOnDuckSpeaker(wav, beakCb)
            }
          }
          if (played) {
            onSpeechFinished()
            return@launch
          }
          duckSpeakerFailed = true
          _state.update {
            it.copy(
              duckAudioConnected = duckAudio.isConnected,
              lastDecision = "Hinweis: Enten-Lautsprecher (9446) kurzzeitig nicht erreichbar – Ausgabe über Handy-Lautsprecher.",
            )
          }
        }
      }
      if (!duckSpeakerFailed && _state.value.useDuckSpeaker && _state.value.liveDuckConnected && !duckAudio.isConnected) {
        _state.update {
          it.copy(lastDecision = "Hinweis: Enten-Audio (9446) getrennt – Ausgabe über Handy-Lautsprecher.")
        }
      }
      tts.speakOffline(
        text = clean,
        onStart = {
          _state.update { it.copy(localSpeaking = true) }
          startLiveBeakTalkLoop()
        },
        onDone = onSpeechFinished,
      )
    }
  }

  private fun startLiveBeakTalkLoop() {
    beakTalkJob?.cancel()
    if (!_state.value.liveDuckConnected || !webRtcController.isDataChannelOpen) return
    beakTalkJob = viewModelScope.launch {
      val pattern = doubleArrayOf(0.90, 0.15, 0.98, 0.25, 0.80, 0.10)
      var idx = 0
      while (isActive && _state.value.localSpeaking && webRtcController.isDataChannelOpen) {
        dispatchRpc("robot.mouth", mapOf("open" to pattern[idx % pattern.size]), continuousNotify = true)
        idx++
        delay(110L)
      }
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
    }
  }

  private fun sendCurrentHeadPose() {
    if (safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) return
    if (_state.value.liveDuckConnected && !webRtcController.isDataChannelOpen) return
    dispatchRpc(
      "robot.head",
      mapOf(
        "neck_pitch" to curNeckPitch.toDouble(),
        "head_pitch" to curHeadPitch.toDouble(),
        "head_yaw" to curHeadYaw.toDouble(),
        "head_roll" to curHeadRoll.toDouble(),
      ),
      continuousNotify = true,
    )
  }

  /**
   * Active Face Gaze Tracking (ML Kit ~25 ms):
   * Lifts the duck's head UP (negative head_pitch in Pollen kinematics!) and tracks the user's face
   * into the center of her live camera view.
   */
  fun lookAtFaceNow(steps: Int = 2, announce: Boolean = false) {
    if (safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) {
      if (announce) {
        val msg = "Zum Anschauen schalte bitte mindestens auf Stufe 2 (Kopf)."
        _state.update { it.copy(lastReply = msg, lastDecision = msg) }
      }
      return
    }
    if (!_state.value.liveDuckConnected) return
    faceGazeJob?.cancel()
    faceGazeJob = viewModelScope.launch {
      // Immediately lift head UP from floor-gaze toward human face height
      if (curHeadPitch > -0.18f) {
        curNeckPitch = -0.15f
        curHeadPitch = -0.38f
        curHeadRoll = 0f
      }
      sendCurrentHeadPose()

      if (!_state.value.mediaConnected || !_state.value.cameraEnabled || _state.value.cameraCovered) {
        return@launch
      }

      var lockedOnFace = false
      for (step in 0 until steps.coerceIn(1, 3)) {
        delay(if (step == 0) 320L else 280L)
        if (!isActive || visualTaskJob?.isActive == true) return@launch
        val jpg = captureLiveFrameSuspend("face", timeoutMs = 1_500L) ?: break
        val box = faceRec.detectLargestFaceBox(jpg)
        if (box != null) {
          lockedOnFace = true
          val dx = box.centerX - 0.50f // >0 = face is to the RIGHT in image -> yaw must decrease
          val dy = box.centerY - 0.42f // <0 = face is near TOP in image -> pitch must become more negative (BEAK UP)
          curHeadYaw = (curHeadYaw - dx * 0.85f).coerceIn(-0.90f, 0.90f)
          curHeadPitch = (curHeadPitch + dy * 0.80f).coerceIn(-0.80f, 0.25f)
          curNeckPitch = (curHeadPitch * 0.38f).coerceIn(-0.30f, 0.10f)
          sendCurrentHeadPose()
          _state.update {
            it.copy(
              lastTeleopLine = "Blick auf Gesicht · pitch=%.2f yaw=%.2f".format(curHeadPitch, curHeadYaw),
            )
          }
          if (kotlin.math.abs(dx) < 0.08f && kotlin.math.abs(dy) < 0.08f) break
        } else if (step == 0) {
          // No face visible yet: lift head higher so she looks UP at a standing/sitting person instead of the floor!
          curNeckPitch = -0.22f
          curHeadPitch = -0.52f
          curHeadYaw = 0f
          sendCurrentHeadPose()
        }
      }
      if (announce) {
        val msg = if (lockedOnFace) "Ich sehe dich und schaue dich an!" else "Ich schaue hoch zu dir!"
        _state.update { it.copy(lastDecision = "Blickkontakt: $msg (pitch=%.2f, yaw=%.2f)".format(curHeadPitch, curHeadYaw)) }
      }
    }
  }

  /**
   * Latency-Bridging Quack + Curious Head Tilt + Face Gaze while Local Gemma 4 (or Cloud text/vision) thinks!
   * Gives immediate, lively physical feedback during 0.7–2.5 s inference latency.
   */
  private fun triggerThinkingBridge(isVisual: Boolean = false) {
    if (!_state.value.liveDuckConnected) return
    val soundTag = if (isVisual || !thinkingQuackToggle) "inquire" else "chirp"
    thinkingQuackToggle = !thinkingQuackToggle
    dispatchRpc("robot.sound", mapOf("tag" to soundTag), surfaceErrors = false)
    if (webRtcController.isDataChannelOpen) {
      viewModelScope.launch {
        dispatchRpc("robot.mouth", mapOf("open" to 0.78), continuousNotify = true)
        delay(220L)
        if (!_state.value.localSpeaking) {
          dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
        }
      }
    }
    if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level && webRtcController.isDataChannelOpen) {
      curHeadRoll = if (thinkingQuackToggle) 0.22f else -0.22f
      if (curHeadPitch > -0.18f) {
        curNeckPitch = -0.15f
        curHeadPitch = -0.36f
      }
      sendCurrentHeadPose()
      if (!isVisual) {
        lookAtFaceNow(steps = 1, announce = false)
      }
    }
  }

  private fun straightenHeadAfterThinking() {
    if (curHeadRoll != 0f && safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
      curHeadRoll = 0f
      sendCurrentHeadPose()
    }
  }

  private fun stopLiveBeakTalkLoop() {
    beakTalkJob?.cancel()
    beakTalkJob = null
    if (_state.value.liveDuckConnected && webRtcController.isDataChannelOpen) {
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
    }
  }

  private fun stopSpokenReplyAndBeak() {
    tts.stopSpeaking()
    if (duckAudio.isConnected) {
      viewModelScope.launch(Dispatchers.IO) {
        duckAudio.endSpeakerStream()
        duckAudio.flushSpeaker()
      }
    }
    stopLiveBeakTalkLoop()
    _state.update { it.copy(localSpeaking = false) }
  }

  /**
   * 1-tap switcher directly at the Talk button:
   * - "local": 100% offline Gemma 4 E4B + High German female offline voice
   * - "gemini": Gemini Live 1 (requires saved Gemini key in Keystore)
   * - "openai": OpenAI Realtime (requires saved OpenAI key in Keystore)
   */
  fun switchTalkMode(mode: String) {
    when (mode) {
      "local" -> {
        if (liveClient.isActive()) liveClient.disconnect()
        val localId = _state.value.modelProfiles.firstOrNull { !it.isCloud }?.id ?: ModelCatalog.defaults.first().id
        val localRef = ModelSelectionRef(
          provider = ProviderKind.LOCAL,
          modelId = _state.value.activeLiteRtModelName ?: "gemma-4-e4b-it",
          displayName = _state.value.activeLiteRtModelName ?: "Gemma 4 E4B (Lokal)",
        )
        val nextRouting = _state.value.routing.copy(
          chatModel = localRef,
          useRealtimeVoiceWhenAvailable = false,
        )
        providerPrefs.saveRoutingConfig(nextRouting)
        uiPrefs.edit().putBoolean("allow_cloud", false).apply()
        _state.update {
          it.copy(
            allowCloud = false,
            liveConnected = false,
            selectedModelId = localId,
            routing = nextRouting,
            liveStatus = "Lokal aktiv (Gemma 4 E4B offline).",
            lastDecision = "Sprachmodus: 100 % Lokal (Gemma 4 E4B offline).",
          )
        }
      }
      "gemini" -> {
        if (!creds.hasApiKey("gemini")) {
          _state.update {
            it.copy(
              lastReply = "Für Gemini Live bitte zuerst deinen Gemini API-Key in ⚙ Einstellungen → KI-Modell & Cloud speichern.",
              lastDecision = "Gemini Live benötigt gespeicherten Gemini API-Key.",
            )
          }
          return
        }
        if (liveClient.isActive()) liveClient.disconnect()
        val gemProf = _state.value.modelProfiles.firstOrNull { it.provider == ProviderKind.GEMINI && it.supportsRealtimeAudio }
          ?: _state.value.modelProfiles.firstOrNull { it.provider == ProviderKind.GEMINI }
        val gemId = gemProf?.id ?: _state.value.selectedModelId
        val nextRouting = _state.value.routing.copy(
          voiceLiveModel = ModelSelectionRef(
            provider = ProviderKind.GEMINI,
            modelId = gemProf?.modelName ?: LiveProvider.GEMINI_LIVE.defaultModel,
            displayName = gemProf?.label ?: "Gemini Live 1",
          ),
          useRealtimeVoiceWhenAvailable = true,
        )
        providerPrefs.saveRoutingConfig(nextRouting)
        uiPrefs.edit().putBoolean("allow_cloud", true).apply()
        _state.update {
          it.copy(
            allowCloud = true,
            liveConnected = false,
            liveProvider = LiveProvider.GEMINI_LIVE,
            selectedModelId = gemId,
            routing = nextRouting,
            liveStatus = "Gemini Live 1 bereit – tippe auf „Sprechen“.",
            lastDecision = "Sprachmodus: Cloud (Gemini Live 1).",
          )
        }
      }
      "openai" -> {
        if (!creds.hasApiKey("openai")) {
          _state.update {
            it.copy(
              lastReply = "Für OpenAI Realtime bitte zuerst deinen OpenAI API-Key in ⚙ Einstellungen → KI-Modell & Cloud speichern.",
              lastDecision = "OpenAI Live benötigt gespeicherten OpenAI API-Key.",
            )
          }
          return
        }
        if (liveClient.isActive()) liveClient.disconnect()
        val oaiProf = _state.value.modelProfiles.firstOrNull { it.provider == ProviderKind.OPENAI && it.supportsRealtimeAudio }
          ?: _state.value.modelProfiles.firstOrNull { it.provider == ProviderKind.OPENAI }
        val oaiId = oaiProf?.id ?: _state.value.selectedModelId
        val nextRouting = _state.value.routing.copy(
          voiceLiveModel = ModelSelectionRef(
            provider = ProviderKind.OPENAI,
            modelId = oaiProf?.modelName ?: LiveProvider.OPENAI_REALTIME.defaultModel,
            displayName = oaiProf?.label ?: "OpenAI Realtime",
          ),
          useRealtimeVoiceWhenAvailable = true,
        )
        providerPrefs.saveRoutingConfig(nextRouting)
        uiPrefs.edit().putBoolean("allow_cloud", true).apply()
        _state.update {
          it.copy(
            allowCloud = true,
            liveConnected = false,
            liveProvider = LiveProvider.OPENAI_REALTIME,
            selectedModelId = oaiId,
            routing = nextRouting,
            liveStatus = "OpenAI Realtime bereit – tippe auf „Sprechen“.",
            lastDecision = "Sprachmodus: Cloud (OpenAI Realtime).",
          )
        }
      }
    }
  }

  fun toggleHandsFreeDialog() {
    val next = !_state.value.handsFreeDialog
    _state.update {
      it.copy(
        handsFreeDialog = next,
        lastDecision = if (next) "Freihändiges Dauergespräch aktiv (hört nach jeder Antwort automatisch wieder zu)." else "Freihändiges Dauergespräch beendet.",
      )
    }
    if (!next) stt.stopListening()
  }

  /**
   * Smart primary talk trigger:
   * - If currently speaking or listening -> interrupts cleanly (barge-in!).
   * - If Cloud Opt-In + Cloud Realtime profile + matching API key exist -> starts Cloud Live Audio.
   * - Otherwise (DEFAULT!) -> starts 100% offline German STT -> Gemma 4 E4B / SafetyParser -> Spoken German TTS + live beak sync!
   */
  fun onTalkTrigger(micPermissionGranted: Boolean) {
    val cur = _state.value
    if (cur.liveConnected) {
      stopLiveSession()
      return
    }
    if (cur.localListening) {
      stt.stopListening()
      _state.update { it.copy(localListening = false, localPartialStt = "", lastDecision = "Zuhören gestoppt.") }
      return
    }
    if (cur.localSpeaking) {
      stopSpokenReplyAndBeak()
      if (!micPermissionGranted) return
    }
    if (!micPermissionGranted) {
      _state.update {
        it.copy(
          lastReply = "Bitte erlaube kurz das Mikrofon, damit ich dich hören kann!",
          lastDecision = "Mikrofon-Berechtigung benötigt.",
        )
      }
      return
    }

    // Use Cloud Live Audio ONLY when explicitly opted-in, a Realtime model is selected, and API key is stored
    val routingVoice = cur.routing.voiceLiveModel
    val realtimeProv: ProviderKind? = when {
      cur.routing.useRealtimeVoiceWhenAvailable && routingVoice != null &&
        (routingVoice.provider == ProviderKind.GEMINI || routingVoice.provider == ProviderKind.OPENAI) -> routingVoice.provider
      cur.activeProfile.supportsRealtimeAudio &&
        (cur.activeProfile.provider == ProviderKind.GEMINI || cur.activeProfile.provider == ProviderKind.OPENAI) -> cur.activeProfile.provider
      else -> null
    }
    val useCloudLive = cur.allowCloud && realtimeProv != null && !creds.loadApiKey(realtimeProv.code).isNullOrBlank()
    if (useCloudLive && realtimeProv != null) {
      val prov = if (realtimeProv == ProviderKind.GEMINI) LiveProvider.GEMINI_LIVE else LiveProvider.OPENAI_REALTIME
      selectLiveProvider(prov)
      startLiveSession(enableMic = true)
      return
    }

    startLocalVoiceListen()
  }

  fun startLocalVoiceListen() {
    stopSpokenReplyAndBeak()
    viewModelScope.launch {
      val duckReady = if (_state.value.useDuckMic) ensureDuckAudioConnected() else false
      val useDuckMicNow = _state.value.useDuckMic && duckReady && android.os.Build.VERSION.SDK_INT >= 33
      val listenLabel = if (useDuckMicNow) "Enten-Mikro hört zu…" else "Handy-Mikro hört zu…"
      _state.update { it.copy(localListening = true, localPartialStt = listenLabel, duckMicLevel = 0f) }

      stt.startListening(
        useExternalDuckMicPipe = useDuckMicNow,
        onReady = {
          _state.update {
            it.copy(
              localListening = true,
              localPartialStt = if (useDuckMicNow) "Sprich direkt zur Ente (Enten-Mikro aktiv)…" else "Sprich ins Handy…",
            )
          }
          if (useDuckMicNow) {
            duckAudio.startMicCapture { pcm16k, rms ->
              stt.feedDuckMicPcm16k(pcm16k)
              _state.update { st -> st.copy(duckMicLevel = rms) }
            }
          }
        },
        onPartial = { partial ->
          _state.update { it.copy(localPartialStt = "„$partial“") }
        },
        onFinal = { spoken ->
          if (useDuckMicNow) duckAudio.stopMicCapture()
          val cleanSpoken = spoken.trim()
          // Ignore tiny stray noise blips (< 3 letters) so room clicks don't trigger phantom answers
          if (cleanSpoken.length < 3 || cleanSpoken.count { it.isLetter() } < 2) {
            _state.update { it.copy(localListening = false, duckMicLevel = 0f, localPartialStt = "", lastDecision = "Kurzes Störgeräusch ignoriert („$cleanSpoken“).") }
            return@startListening
          }
          _state.update { it.copy(localListening = false, duckMicLevel = 0f, localPartialStt = "Du: „$cleanSpoken“", liveUserTranscript = cleanSpoken) }
          sendUtterance(cleanSpoken, InputSource.USER_VOICE)
        },
        onError = { errMsg ->
          if (useDuckMicNow) duckAudio.stopMicCapture()
          _state.update { it.copy(localListening = false, duckMicLevel = 0f, localPartialStt = "", lastDecision = errMsg) }
        },
      )
    }
  }

  fun sendUtterance(rawText: String, source: InputSource = InputSource.USER_VOICE) {
    val text = rawText.trim()
    if (text.isEmpty()) return
    val nowMs = System.currentTimeMillis()
    val parsed = SafetyParser.parse(text, source)

    // 1. Deterministic safety gatekeeper ALWAYS runs first (never bypassed by Local or Cloud LLM!)
    if (parsed.intent == Intent.STOP) {
      sendStop()
      return
    }
    if (parsed.intent == Intent.QUIET) {
      stt.stopListening()
      stopSpokenReplyAndBeak()
      if (liveClient.isActive()) liveClient.disconnect()
      val msg = pet.onRejection(nowMs)
      _state.update {
        it.copy(
          liveConnected = false,
          localListening = false,
          handsFreeDialog = false,
          petState = pet.snapshot(),
          lastDecision = "Ruhemodus sofort aktiviert (mind. 30 Min Pause).",
          lastReply = msg,
        )
      }
      return
    }
    if (parsed.intent != Intent.NONE) {
      val tel = activeTelemetry()
      val dec = safety.evaluate(parsed.intent, tel, nowMs)
      if (dec.allowed && dec.rpcMethod != null) {
        if (parsed.intent == Intent.LOOK_AT_USER) {
          lookAtFaceNow(steps = 3, announce = true)
        } else if (parsed.intent == Intent.NOD) {
          viewModelScope.launch {
            val savedPitch = curHeadPitch.coerceAtMost(-0.22f)
            curHeadPitch = 0.18f
            sendCurrentHeadPose()
            delay(260L)
            curHeadPitch = savedPitch
            sendCurrentHeadPose()
          }
        } else {
          val isContinuous = dec.rpcMethod in setOf("robot.head", "robot.move", "robot.mouth")
          dispatchRpc(dec.rpcMethod, dec.rpcParams, continuousNotify = isContinuous, surfaceErrors = true) { ok, info ->
            if (!ok) {
              _state.update { it.copy(lastDecision = "Hinweis (${dec.rpcMethod}): $info", lastReply = "Hinweis (${dec.rpcMethod}): $info") }
            }
          }
        }
        if (dec.actionCode == "send_sound_quack" && _state.value.mediaConnected) {
          animateLiveBeakQuack()
        }
        if (dec.actionCode == "send_sit_toggle") {
          safety.notifyPostureConfirmed()
          if (parsed.intent == Intent.STAND) {
            viewModelScope.launch {
              delay(1_300L)
              ensureWalkPolicyEnabled()
            }
          }
        }
      }
      val newTel = activeTelemetry()
      val replyMsg = if (dec.actionCode == "send_sound_quack" && !_state.value.liveDuckConnected) {
        "Quak! (Simulation – verbinde deine Ente für echten Entenlaut)"
      } else {
        dec.userMessageDe
      }
      _state.update {
        it.copy(
          posture = newTel.posture,
          lastDecision = "Deterministisch (${dec.actionCode}): $replyMsg",
          lastReply = replyMsg,
        )
      }
      if (dec.actionCode != "send_sound_quack") speakReplyWithBeak(replyMsg)
      return
    }

    val norm = SafetyParser.normalize(text)

    // Natural voice learning: "Wenn ich <Trigger> sage, <Aktionen>"
    val routineMatch = Regex("""wenn\s+ich\s+([a-zäöüß0-9\s]{2,28}?)\s+sage[,:]?\s+(.+)""").find(norm)
    if (routineMatch != null) {
      val phrase = routineMatch.groupValues[1].trim()
      val actText = routineMatch.groupValues[2].trim()
      val parsedActs = mutableListOf<String>()
      if (actText.contains("schief")) parsedActs.add("head_tilt")
      if (actText.contains("nick")) parsedActs.add("nod")
      if (actText.contains("quak")) parsedActs.add("quack")
      if (actText.contains("freu")) parsedActs.add("happy")
      if (actText.contains("neugier")) parsedActs.add("curious")
      if (actText.contains("links")) parsedActs.add("look_left")
      if (actText.contains("rechts")) parsedActs.add("look_right")
      if (actText.contains("schüttel") || actText.contains("nein")) parsedActs.add("shake_no")
      val acts = parsedActs.distinct().take(3)
      if (acts.isNotEmpty()) {
        proposeRoutine(phrase, acts.joinToString(","))
        val reply = "Verstanden! Wenn du „$phrase“ sagst, mache ich ${acts.joinToString(" und ")}. Sag „Genau so“ zum Merken!"
        _state.update { it.copy(lastReply = reply) }
        speakReplyWithBeak(reply)
        return
      }
    }

    // Natural object learning: "Das ist der Christbaum, merk dir das" / "Merk dir das als mein Lieblingshäferl"
    val learnObjMatch = Regex("""(?:das\s+ist\s+(?:ein|eine|der|die|das|mein|meine)?\s*([a-zäöüß0-9\-\s]{2,32}?)(?:\s+merk\s+dir|\s+merke\s+dir|$)|merk(?:e)?\s+dir\s+(?:das\s+als\s+|den\s+|die\s+|das\s+)?([a-zäöüß0-9\-\s]{2,32}))""").find(norm)
    if (learnObjMatch != null && (norm.contains("merk") || norm.startsWith("das ist mein") || norm.startsWith("das ist der ") || norm.startsWith("das ist die ") || norm.startsWith("das ist das "))) {
      val rawLabel = (learnObjMatch.groupValues[1].ifBlank { learnObjMatch.groupValues[2] })
        .replace(Regex("""\b(das|bitte|mal|hier|jetzt)\b"""), "")
        .trim()
      if (rawLabel.length >= 2) {
        val niceLabel = rawLabel.replaceFirstChar { it.uppercase() }
        learnObjectFromLiveCamera(niceLabel)
        return
      }
    }

    // Supervised visual approach, direct self-walking & natural German target navigation!
    // P1.5: Guard all secondary movement/skill keyword triggers against negations & questions
    if (!SafetyParser.isNegatedOrQuestion(text)) {
      if (handleMovementOrNavigationUtterance(norm)) {
        return
      }

      // Built-in Pollen Microduck skills & play modes triggered verbally (always gated by OperatingLevel!)
      when {
        norm.contains("licht an") || norm.contains("taschenlampe an") -> {
          setFlashlight(true); return
        }
        norm.contains("licht aus") || norm.contains("taschenlampe aus") -> {
          setFlashlight(false); return
        }
        norm.contains("taschenlampe") -> {
          triggerBuiltinSkill("flashlight"); return
        }
        norm.contains("theremin") -> {
          triggerBuiltinSkill("theremin"); return
        }
        norm.contains("laser") -> {
          triggerBuiltinSkill("laser"); return
        }
        norm.contains("fussball") || norm.contains("fußball") -> {
          triggerBuiltinSkill(if (norm.contains("selbst") || norm.contains("auto")) "soccer_auto" else "soccer"); return
        }
        norm.contains("erkunde") || norm.contains("autonom") -> {
          triggerBuiltinSkill("autonomous"); return
        }
        norm.contains("freu dich") -> {
          triggerBuiltinSkill("happy"); return
        }
        norm.contains("schau nach links") -> {
          sendHeadSteer(-0.30f, 0.55f); return
        }
        norm.contains("schau nach rechts") -> {
          sendHeadSteer(-0.30f, -0.55f); return
        }
        norm.contains("schau hoch") || norm.contains("schau nach oben") -> {
          sendHeadSteer(-0.55f, 0f); return
        }
        norm.contains("schau runter") || norm.contains("schau nach unten") -> {
          sendHeadSteer(0.30f, 0f); return
        }
      }
    }

    if ((norm == "genau so" || norm == "genau") && pendingRoutine != null) {
      val (id, phrase, acts) = pendingRoutine!!
      db.upsertRoutine(id, phrase, acts)
      pendingRoutine = null
      _state.update {
        it.copy(
          routines = db.listRoutines(),
          pendingRoutineText = null,
          lastDecision = "Routine „$phrase“ nach Bestätigung gespeichert.",
          lastReply = "Gemerkt! Bei „$phrase“ mache ich: ${acts.joinToString(", ")}.",
        )
      }
      return
    }

    if (norm.contains("brav gemacht") || norm.contains("gute ente") || norm.contains("besonders lustig") || norm == "brav") {
      val msg = pet.onPraise()
      if (_state.value.liveDuckConnected) {
        dispatchRpc("robot.sound", mapOf("tag" to "coo"))
      }
      _state.update { it.copy(petState = pet.snapshot(), lastReply = msg, lastDecision = "Positives Feedback gespeichert.") }
      return
    }
    if (norm.contains("mach das bitte nicht mehr") || norm.contains("nicht mehr machen")) {
      val msg = pet.onNegativeFeedback()
      _state.update { it.copy(petState = pet.snapshot(), lastReply = msg, lastDecision = "Negatives Feedback berücksichtigt.") }
      return
    }

    val matchedRoutine = db.listRoutines().firstOrNull { norm.contains(SafetyParser.normalize(it.triggerPhrase)) }
    if (matchedRoutine != null) {
      if (safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) {
        val msg = "Ich kenn „${matchedRoutine.triggerPhrase}“, darf mich in Stufe 1 aber nicht bewegen."
        _state.update { it.copy(lastReply = msg, lastDecision = "Gelernte Routine „${matchedRoutine.triggerPhrase}“ (Stufe 1 gesperrt).") }
        return
      }
      val msg = "Mach ich gern: ${matchedRoutine.actions.joinToString(", ")}!"
      _state.update { it.copy(lastReply = msg, lastDecision = "Gelernte Routine „${matchedRoutine.triggerPhrase}“ ausgeführt.") }
      viewModelScope.launch {
        for ((idx, act) in matchedRoutine.actions.withIndex()) {
          if (!isActive || safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) break
          executeRoutineAction(act)
          if (idx < matchedRoutine.actions.lastIndex) delay(500L)
        }
      }
      return
    }

    val cur = _state.value
    if (norm.contains("wer ist da") || norm.contains("erkennst du mich") || norm.contains("wer bin ich") || norm.contains("kennst du mich")) {
      if (cur.mediaConnected && cur.cameraEnabled && !cur.cameraCovered) {
        _state.update { it.copy(lastReply = "Moment, ich schau hoch und erkenne dich durch meine Kamera…") }
        viewModelScope.launch {
          if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
            if (curHeadPitch > -0.20f) {
              curNeckPitch = -0.15f
              curHeadPitch = -0.38f
              curHeadYaw = 0f
              curHeadRoll = 0f
              sendCurrentHeadPose()
              delay(420L)
            }
          }
          webRtcController.captureFrame("face")
        }
        return
      }
    }
    if (norm.contains("was halte") || norm.contains("welche farbe") || norm.contains("siehst du") || norm.contains("was ist das") || norm.contains("schau mal") || norm.contains("was liegt") || norm.contains("wie sehe ich")) {
      if (!cur.cameraEnabled || cur.cameraCovered) {
        val msg = "Meine Kamera ist aus oder verdeckt – ich kann gerade nichts sicher sehen."
        _state.update {
          it.copy(
            lastReply = msg,
            lastDecision = "Kamera verdeckt/aus erkannt.",
          )
        }
        speakReplyWithBeak(msg)
        return
      }
      if (cur.mediaConnected) {
        pendingVoiceVisionQuestion = "Der Nutzer fragt: „$text“. Schau dir das Bild aus deiner Enten-Kamera an und antworte kurz, freundlich und auf klarem Hochdeutsch."
        _state.update { it.copy(lastReply = "Moment, ich schau mal durch meine Enten-Kamera…") }
        webRtcController.captureFrame("vision")
        return
      }
    }

    // If a Cloud Live session is currently open, inject text directly into the live stream!
    if (cur.liveConnected && liveClient.isActive()) {
      liveClient.sendTextTurn(text)
      _state.update {
        it.copy(
          liveUserTranscript = text,
          lastDecision = "An laufende Live-Sitzung (${cur.liveProvider.labelDe}) gesendet.",
        )
      }
      return
    }

    val profile = cur.activeProfile
    val chatTarget = if (cur.routing.chatModel.isConfigured) {
      cur.routing.chatModel
    } else {
      ModelSelectionRef(profile.provider, profile.modelName, profile.label)
    }
    val sysPrompt = buildDuckSystemPrompt()

    if (chatTarget.provider != ProviderKind.LOCAL) {
      if (chatTarget.isCloud && !cur.allowCloud) {
        _state.update {
          it.copy(
            lastReply = "Cloud-Schutz aktiv (Offline-Standard). Bitte unter KI-Modell & Cloud erst Cloud erlauben oder lokales Modell wählen.",
            lastDecision = "Cloud-Aufruf blockiert (Offline-Schutz).",
          )
        }
        return
      }
      val cfg = cur.providerConfigs[chatTarget.provider] ?: ProviderConfig(provider = chatTarget.provider)
      val key = creds.loadApiKey(chatTarget.provider.code)
      _state.update { it.copy(lastReply = "Denke über ${chatTarget.displayName}…") }
      triggerThinkingBridge(isVisual = false)
      viewModelScope.launch {
        val res = ProviderRegistryClient.invoke(
          config = cfg,
          target = chatTarget,
          apiKey = key,
          allowCloud = cur.allowCloud,
          systemPrompt = sysPrompt,
          userText = text,
          imageJpegBytes = null,
          maxOutputTokens = 200,
        )
        straightenHeadAfterThinking()
        _state.update {
          it.copy(
            lastReply = res.reply,
            lastDecision = "${chatTarget.provider.labelDe} (${chatTarget.modelId}, ${res.latencyMs} ms, ohne Motorbefehl)",
          )
        }
        if (res.ok) speakReplyWithBeak(res.reply)
      }
      return
    }

    // Local on-device LiteRT-LM execution when a cached .litertlm file is available!
    val cachedFile = cur.cachedLiteRtModels.firstOrNull { it.name == cur.activeLiteRtModelName }
      ?: cur.cachedLiteRtModels.firstOrNull()
    if (cachedFile != null) {
      _state.update { it.copy(lastReply = "Denke lokal auf dem Gerät (${cachedFile.name})…") }
      triggerThinkingBridge(isVisual = false)
      viewModelScope.launch {
        val res = liteRt.generate(cachedFile.file, sysPrompt, text) { partial ->
          _state.update { it.copy(lastReply = partial) }
        }
        straightenHeadAfterThinking()
        _state.update {
          it.copy(
            lastReply = res.reply,
            lastDecision = "LiteRT-LM ${res.backendUsed} (${res.modelName}): TTFT ${res.ttftMs} ms, Gesamt ${res.totalMs} ms",
          )
        }
        if (res.ok) {
          speakReplyWithBeak(res.reply)
        }
      }
      return
    }

    _state.update {
      it.copy(
        lastReply = "Lokal verstanden (${profile.modelName}): „$text“. Wähle unter Modelle deine Gemma-4-.litertlm-Datei für echte On-Device-Inferenz (LiteRT-LM 0.21.0 ist bereit).",
        lastDecision = "Lokaler Offline-Kern aktiv (noch keine .litertlm-Datei importiert, kein Cloud-Fallback).",
      )
    }
  }

  // ── Cloud Live Realtime Audio (Gemini Live 1 & OpenAI Realtime) ────────────

  fun selectLiveProvider(provider: LiveProvider) {
    _state.update { it.copy(liveProvider = provider) }
  }

  fun startLiveSession(enableMic: Boolean) {
    val cur = _state.value
    if (!cur.allowCloud) {
      _state.update {
        it.copy(
          liveStatus = "Blockiert: Bitte zuerst „Cloud-Modelle erlauben (Opt-In)“ aktivieren.",
          lastDecision = "Live-Audio blockiert (Offline-Schutz aktiv).",
        )
      }
      return
    }
    val prov = cur.liveProvider
    val keyName = if (prov == LiveProvider.GEMINI_LIVE) "gemini" else "openai"
    val apiKey = creds.loadApiKey(keyName)
    if (apiKey.isNullOrBlank()) {
      _state.update {
        it.copy(
          liveStatus = "Kein ${keyName.uppercase()} API-Key im Android Keystore gespeichert.",
          lastDecision = "Live-Audio braucht gespeicherten API-Key.",
        )
      }
      return
    }
    val routingVoice = cur.routing.voiceLiveModel
    val modelName = when {
      routingVoice != null &&
        ((prov == LiveProvider.GEMINI_LIVE && routingVoice.provider == ProviderKind.GEMINI) ||
          (prov == LiveProvider.OPENAI_REALTIME && routingVoice.provider == ProviderKind.OPENAI)) -> routingVoice.modelId
      cur.activeProfile.supportsRealtimeAudio &&
        ((prov == LiveProvider.GEMINI_LIVE && cur.activeProfile.provider == ProviderKind.GEMINI) ||
          (prov == LiveProvider.OPENAI_REALTIME && cur.activeProfile.provider == ProviderKind.OPENAI)) -> cur.activeProfile.modelName
      else -> prov.defaultModel
    }

    _state.update { it.copy(liveUserTranscript = "", liveModelTranscript = "", lastReply = "Verbinde mit ${prov.labelDe} ($modelName)…") }
    viewModelScope.launch {
      val duckAudioOk = if (_state.value.useDuckMic || _state.value.useDuckSpeaker) {
        ensureDuckAudioConnected()
      } else {
        false
      }
      if ((_state.value.useDuckSpeaker || _state.value.useDuckMic) && _state.value.liveDuckConnected && !duckAudioOk) {
        _state.update {
          it.copy(
            liveStatus = "Hinweis: Enten-Audio (9446) nicht erreichbar → Handy-Audio aktiv (starte ggf. Audio-Assistent).",
          )
        }
      }
      liveClient.connect(
        provider = prov,
        modelName = modelName,
        apiKey = apiKey,
        systemPrompt = buildDuckSystemPrompt(),
        enableMic = enableMic,
        listener = object : LiveSessionListener {
          override fun onStatus(status: String, connected: Boolean) {
            if (connected && prov == LiveProvider.GEMINI_LIVE) {
              startLiveCameraFeedToGemini()
            } else if (!connected) {
              liveVideoFeedJob?.cancel()
              liveVideoFeedJob = null
            }
            if (connected && safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
              lookAtFaceNow(steps = 2, announce = false)
            }
            _state.update {
              it.copy(
                liveConnected = connected,
                liveStatus = status,
                lastReply = if (connected) {
                  val audioTag = if (it.useDuckSpeaker && it.duckAudioConnected) "Enten-Audio" else "Handy-Audio"
                  if (it.mediaConnected && prov == LiveProvider.GEMINI_LIVE) "Live verbunden ($audioTag · Kamera & Bewegung aktiv) – sprich einfach los!"
                  else "Live verbunden (${prov.labelDe} · $audioTag) – sprich einfach los!"
                } else it.lastReply,
                lastDecision = "Cloud-Live: $status",
              )
            }
          }

          override fun onToolCall(call: LiveToolCall) {
            handleLiveToolCall(call)
          }

          override fun onUserTranscript(delta: String) {
            val combined = (_state.value.liveUserTranscript + " " + delta).trim().takeLast(320)
            liveUserTurnBuf = (liveUserTurnBuf + " " + delta).trim().takeLast(240)
            _state.update { it.copy(liveUserTranscript = combined) }

            // Immediate priority STOP check on every single fragment!
            val parsedNow = SafetyParser.parse(delta, InputSource.USER_VOICE)
            if (parsedNow.intent == Intent.STOP) {
              sendStop()
              return
            }

            // Debounce 550 ms on the accumulated live user phrase so multi-word spoken commands
            // like "Geh auf den Christbaum zu" or "Dreh dich nach links" are caught completely!
            val snapshotBuf = liveUserTurnBuf
            liveCmdDebounceJob?.cancel()
            liveCmdDebounceJob = viewModelScope.launch {
              delay(550L)
              val normBuf = SafetyParser.normalize(snapshotBuf)
              val now = System.currentTimeMillis()
              if (normBuf.isEmpty() || (normBuf == lastLiveCmdTriggered && now - lastLiveCmdAtMs < 4_000L)) return@launch

              val parsedFull = SafetyParser.parse(snapshotBuf, InputSource.USER_VOICE)
              if (parsedFull.intent == Intent.STOP) {
                lastLiveCmdTriggered = normBuf; lastLiveCmdAtMs = now; liveUserTurnBuf = ""
                sendStop()
                return@launch
              }
              if (parsedFull.intent != Intent.NONE) {
                lastLiveCmdTriggered = normBuf; lastLiveCmdAtMs = now; liveUserTurnBuf = ""
                val dec = safety.evaluate(parsedFull.intent, activeTelemetry())
                if (dec.allowed && dec.rpcMethod != null) {
                  if (parsedFull.intent == Intent.LOOK_AT_USER) {
                    lookAtFaceNow(steps = 3, announce = true)
                  } else {
                    dispatchRpc(dec.rpcMethod, dec.rpcParams, continuousNotify = dec.rpcMethod in setOf("robot.head", "robot.move", "robot.mouth"))
                  }
                  if (dec.actionCode == "send_sit_toggle") {
                    safety.notifyPostureConfirmed()
                    if (parsedFull.intent == Intent.STAND) {
                      delay(1_300L)
                      ensureWalkPolicyEnabled()
                    }
                  }
                }
                _state.update { it.copy(lastDecision = "Live-Sprachbefehl (${dec.actionCode}): ${dec.userMessageDe}") }
                return@launch
              }
              if (!SafetyParser.isNegatedOrQuestion(snapshotBuf) && handleMovementOrNavigationUtterance(normBuf)) {
                lastLiveCmdTriggered = normBuf; lastLiveCmdAtMs = now; liveUserTurnBuf = ""
              }
            }
          }

          override fun onModelTranscript(delta: String) {
            liveUserTurnBuf = ""
            _state.update {
              val next = (it.liveModelTranscript + delta).takeLast(420)
              it.copy(liveModelTranscript = next, lastReply = next)
            }
          }

          override fun onBargeIn() {
            liveUserTurnBuf = ""
            _state.update {
              it.copy(
                liveModelTranscript = "",
                lastDecision = "Live Barge-In erkannt · Wiedergabe sofort geleert.",
              )
            }
          }

          override fun onError(message: String) {
            _state.update {
              it.copy(
                liveConnected = false,
                liveStatus = "Fehler: $message",
                lastReply = "Cloud-Live Hinweis: $message",
                lastDecision = "Cloud-Live Fehler: $message",
              )
            }
          }
        },
      )
    }
  }

  /**
   * Executes native robot tool calls from Gemini Live 1 / OpenAI Realtime,
   * always gated by SafetyGatekeeper & real hardware policies, and returns a toolResponse!
   */
  private fun handleLiveToolCall(call: LiveToolCall) {
    viewModelScope.launch {
      val name = call.name.trim()
      val args = call.args
      var ok = true
      var resultMsg = "Ausgeführt."

      when (name) {
        "duck_stop" -> {
          sendStop()
          liveClient.sendToolResponse(call.id, name, "Alle Bewegungen sofort gestoppt.", true)
          return@launch
        }

        "duck_move" -> {
          val dir = args.optString("direction", "forward").lowercase()
          val steps = args.optInt("steps", 2).coerceIn(1, 4)
          val blockReason = checkMotionAllowed(OperatingLevel.SUPERVISED_PLAY, ControlPriority.AI_AGENT, "duck_move")
          if (blockReason != null) {
            ok = false
            resultMsg = blockReason
          } else {
            val (labelDe, vx, vyaw, durMs) = when (dir) {
              "backward" -> Quad("rückwärts", -0.22, 0.0, 700L * steps)
              "left" -> Quad("nach links", 0.0, 0.85, 550L * steps)
              "right" -> Quad("nach rechts", 0.0, -0.85, 550L * steps)
              "turn_around" -> Quad("einmal um", 0.0, 0.90, 1_900L)
              else -> Quad("vorwärts", 0.24, 0.0, 850L * steps)
            }
            _state.update { it.copy(lastDecision = "Live-Tool duck_move($dir, steps=$steps) gestartet", lastTeleopLine = "Tool-Move: $labelDe") }
            val enabled = ensureWalkPolicyEnabled()
            if (!enabled && _state.value.liveDuckConnected) {
              ok = false
              resultMsg = "Lauf-Policy konnte nicht aktiviert werden (prüfe ob Ente verbunden & frei steht)."
            } else {
              executeWalkBurst(vx = vx, vyaw = vyaw, durationMs = durMs, useStartKick = vx != 0.0)
              resultMsg = "Ich habe mich wirklich $labelDe bewegt ($steps Schritte) und sicher angehalten."
            }
          }
        }

        "duck_posture" -> {
          val action = args.optString("action", "stand").lowercase()
          val intent = if (action == "sit") Intent.SIT else Intent.STAND
          val blockReason = checkMotionAllowed(OperatingLevel.SUPERVISED_PLAY, ControlPriority.AI_AGENT, "duck_posture")
          if (blockReason != null) {
            ok = false
            resultMsg = blockReason
          } else {
            val dec = safety.evaluate(intent, activeTelemetry())
            if (!dec.allowed && dec.actionCode != "noop_already_at_target") {
              ok = false
              resultMsg = dec.userMessageDe
            } else {
              if (dec.allowed && dec.rpcMethod != null) {
                dispatchRpc(dec.rpcMethod, dec.rpcParams)
                safety.notifyPostureConfirmed()
                if (intent == Intent.STAND) {
                  delay(1_300L)
                  ensureWalkPolicyEnabled()
                }
              }
              resultMsg = dec.userMessageDe
            }
          }
        }

        "duck_head" -> {
          val action = args.optString("action", "look_at_user").lowercase()
          val blockReason = checkMotionAllowed(OperatingLevel.SEATED_COMPANION, ControlPriority.AI_AGENT, "duck_head")
          if (blockReason != null) {
            ok = false
            resultMsg = blockReason
          } else {
            when (action) {
              "look_at_user" -> { lookAtFaceNow(steps = 3, announce = true); resultMsg = "Ich hebe den Kopf und schaue dich an." }
              "left" -> { sendHeadSteer(-0.30f, 0.55f); resultMsg = "Ich schaue nach links." }
              "right" -> { sendHeadSteer(-0.30f, -0.55f); resultMsg = "Ich schaue nach rechts." }
              "up" -> { sendHeadSteer(-0.55f, 0f); resultMsg = "Ich schaue nach oben." }
              "down" -> { sendHeadSteer(0.25f, 0f); resultMsg = "Ich schaue nach unten." }
              "center" -> { sendHeadSteer(-0.34f, 0f); resultMsg = "Ich schaue geradeaus." }
              "nod" -> { triggerBuiltinSkill("nod"); resultMsg = "Ich habe genickt." }
              "shake_no" -> { executeRoutineAction("shake_no"); resultMsg = "Ich habe den Kopf geschüttelt." }
              "tilt" -> { triggerBuiltinSkill("head_tilt"); resultMsg = "Ich habe den Kopf neugierig schief gelegt." }
              else -> { sendHeadSteer(-0.34f, 0f); resultMsg = "Kopf ausgerichtet." }
            }
          }
        }

        "duck_sound" -> {
          val snd = args.optString("sound", "quack").lowercase()
          triggerBuiltinSkill(if (snd in setOf("quack", "happy", "curious")) snd else "quack")
          resultMsg = "Entenlaut ($snd) abgespielt."
        }

        "duck_flashlight" -> {
          val on = args.optBoolean("on", true)
          setFlashlight(on)
          resultMsg = if (on) "Gesichtslicht eingeschaltet." else "Gesichtslicht ausgeschaltet."
        }

        "duck_search_and_go" -> {
          val target = args.optString("target", "Person").trim().ifEmpty { "Person" }
          val walk = args.optBoolean("walk_to_target", true)
          val reqLvl = if (walk) OperatingLevel.SUPERVISED_PLAY else OperatingLevel.SEATED_COMPANION
          val blockReason = checkMotionAllowed(reqLvl, ControlPriority.AI_AGENT, "duck_search_and_go")
          if (blockReason != null) {
            ok = false
            resultMsg = blockReason
          } else {
            val isPerson = target.equals("Person", ignoreCase = true) || target.equals("Mensch", ignoreCase = true)
            startVisualSearchAndApproach(targetLabel = target, walkToTarget = walk, isPersonSearch = isPerson)
            resultMsg = "Suche nach „$target“ gestartet${if (walk) " (mit vorsichtigem Hinlaufen)" else ""}."
          }
        }

        "duck_recognize_person" -> {
          val (recOk, recDetail) = recognizeFaceLiveSuspend()
          ok = recOk
          resultMsg = recDetail
        }

        else -> {
          ok = false
          resultMsg = "Unbekanntes Werkzeug: $name"
        }
      }

      _state.update { it.copy(lastDecision = "Live-Tool $name → $resultMsg") }
      liveClient.sendToolResponse(call.id, name, resultMsg, ok)
    }
  }

  private suspend fun recognizeFaceLiveSuspend(): Pair<Boolean, String> {
    val cur = _state.value
    if (!cur.personRecognitionEnabled || cur.guestMode) {
      return false to "Gesichtserkennung ist deaktiviert oder Gastmodus aktiv."
    }
    if (!cur.mediaConnected) {
      return false to "Live-Kamera der Ente ist gerade nicht verbunden."
    }
    if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level && curHeadPitch > -0.22f) {
      curNeckPitch = -0.18f
      curHeadPitch = -0.44f
      curHeadYaw = 0f
      curHeadRoll = 0f
      sendCurrentHeadPose()
      delay(420L)
    }
    val jpg = captureLiveFrameSuspend("face", timeoutMs = 2_500L)
      ?: return false to "Konnte gerade kein Kamerabild abrufen."
    val profiles = db.loadConsentedPersonVectors()
    if (profiles.isEmpty()) {
      return false to "Noch keine bekannten Personen in der lokalen Datenbank eingelernt."
    }
    val res = faceRec.recognizeFromJpegBytes(jpg, profiles, enabled = true, guestMode = false)
    val recognizedStr = if (res.recognizedNames.isNotEmpty()) res.recognizedNames.joinToString(" & ") else ""
    _state.update {
      it.copy(
        faceTestResult = res.detail,
        recognizedPersonName = if (recognizedStr.isNotEmpty()) recognizedStr else it.recognizedPersonName,
        lastDecision = "Live-Gesichtserkennung: ${res.detail}",
      )
    }
    return if (res.status == "recognized") {
      true to "Erkannte bekannte Person(en) vor der Kamera: $recognizedStr (${(res.score * 100).toInt()} % Übereinstimmung)."
    } else {
      false to res.detail
    }
  }

  private fun startLiveCameraFeedToGemini() {
    liveVideoFeedJob?.cancel()
    val bridgeMode = _state.value.routing.liveVisionBridge
    if (bridgeMode == LiveVisionBridgeMode.DISABLED || bridgeMode == LiveVisionBridgeMode.EXTERNAL_VISION_SLOT) {
      return
    }
    liveVideoFeedJob = viewModelScope.launch {
      // Wait briefly until setupComplete arrives before streaming any video frames!
      delay(1_200L)
      var frameCounter = 0
      var lastAnnouncedPerson = ""
      while (isActive && liveClient.isActive()) {
        val cur = _state.value
        val allowNativeVideo = cur.routing.liveVisionBridge == LiveVisionBridgeMode.AUTO ||
          cur.routing.liveVisionBridge == LiveVisionBridgeMode.NATIVE_LIVE_VIDEO
        if (liveClient.isReady() && allowNativeVideo && cur.mediaConnected && cur.cameraEnabled && !cur.cameraCovered && visualTaskJob?.isActive != true) {
          val jpg = captureLiveFrameSuspend("live_video", timeoutMs = 1_400L)
          if (jpg != null) {
            liveClient.sendVideoFrameJpeg(jpg)
            // Quiet background SFace-128D recognition on frame 0 and every ~8 s so Gemini Live knows WHO is in front of the duck!
            if (cur.personRecognitionEnabled && !cur.guestMode && (frameCounter % 4 == 0)) {
              val profiles = db.loadConsentedPersonVectors()
              if (profiles.isNotEmpty()) {
                val fRes = faceRec.recognizeFromJpegBytes(jpg, profiles, enabled = true, guestMode = false)
                if (fRes.status == "recognized" && !fRes.personName.isNullOrBlank()) {
                  val nameStr = fRes.recognizedNames.joinToString(" und ")
                  _state.update {
                    it.copy(
                      recognizedPersonName = nameStr,
                      faceTestResult = fRes.detail,
                    )
                  }
                  if (nameStr != lastAnnouncedPerson) {
                    lastAnnouncedPerson = nameStr
                    liveClient.sendTextTurn("[System-Kontext: Deine lokale SFace-Gesichtserkennung hat gerade $nameStr vor deiner Kamera erkannt. Begrüße $nameStr kurz und natürlich mit Namen, falls passend.]")
                  }
                }
              }
            }
            frameCounter++
          }
        }
        delay(2_000L)
      }
    }
  }

  fun stopLiveSession() {
    liveVideoFeedJob?.cancel()
    liveVideoFeedJob = null
    liveClient.disconnect()
    _state.update {
      it.copy(
        liveConnected = false,
        liveStatus = "Live-Audio beendet.",
        lastDecision = "Live-Audio-Sitzung beendet.",
      )
    }
  }

  // ── Local Photo-Based Face Training ────────────────────────────────────────

  fun trainPersonFromPhotos(name: String, consent: Boolean, uris: List<Uri>) {
    val cleanName = name.trim()
    if (!consent || cleanName.isEmpty()) {
      _state.update { it.copy(faceTrainingStatus = "Bitte einen Namen und die Einwilligung bestätigen.") }
      return
    }
    if (uris.isEmpty()) {
      _state.update { it.copy(faceTrainingStatus = "Keine Fotos ausgewählt.") }
      return
    }
    _state.update { it.copy(faceTrainingStatus = "Analysiere ${uris.size} Foto(s) 100 % lokal im RAM (ML Kit)…") }
    viewModelScope.launch {
      val batch = faceRec.extractVectorsFromUris(uris)
      if (!batch.ok) {
        _state.update { it.copy(faceTrainingStatus = batch.detail, lastDecision = batch.detail) }
      } else {
        val id = "person-${SafetyParser.normalize(cleanName).replace(" ", "-")}"
        val saved = db.appendPersonVectors(id, cleanName, true, batch.vectors)
        _state.update {
          it.copy(
            persons = db.listPersons(),
            personRecognitionEnabled = true,
            faceTrainingStatus = "$cleanName gespeichert (${saved.vectorsCount} Gesichtsvektoren, 100 % lokal, Rohfotos verworfen).",
            lastDecision = "Foto-Training lokal abgeschlossen: $cleanName (${batch.facesExtracted} Gesichter).",
          )
        }
      }
    }
  }

  fun testFaceRecognitionFromPhoto(uri: Uri?) {
    if (uri == null) return
    val cur = _state.value
    _state.update { it.copy(faceTestResult = "Prüfe Foto 100 % lokal im RAM…") }
    viewModelScope.launch {
      val profiles = db.loadConsentedPersonVectors()
      val res = faceRec.recognizeFromUri(
        uri = uri,
        profiles = profiles,
        enabled = cur.personRecognitionEnabled,
        guestMode = cur.guestMode,
      )
      _state.update {
        val greet = if (res.recognizedNames.size > 1) {
          "Hallo ${res.recognizedNames.joinToString(" und ")}! Schön euch zu sehen!"
        } else if (res.status == "recognized") {
          "Hallo ${res.personName}! Schön dich zu sehen!"
        } else {
          res.detail
        }
        it.copy(
          faceTestResult = res.detail,
          lastReply = greet,
          lastDecision = "Lokale Gesichtsprüfung: ${res.detail}",
        )
      }
    }
  }

  // ── LiteRT-LM SAF Import & Cache Management ────────────────────────────────

  fun onSafModelSelected(uri: Uri?) {
    if (uri == null) return
    viewModelScope.launch {
      _state.update { it.copy(liteRtStatus = "Starte lokalen Import in App-Cache…") }
      val imported = liteRt.importFromSaf(uri) { progress ->
        _state.update { it.copy(liteRtStatus = progress) }
      }
      if (imported == null) {
        _state.update { it.copy(liteRtStatus = "SAF-Datei konnte nicht gelesen werden.") }
      } else {
        val list = liteRt.listCachedModels()
        _state.update {
          it.copy(
            cachedLiteRtModels = list,
            activeLiteRtModelName = imported.name,
            liteRtStatus = "LiteRT-LM bereit · ${imported.name} (${imported.sizeMb} MiB lokal gecacht)",
            lastDecision = "On-Device Modell gecacht: ${imported.name} (${imported.sizeMb} MiB).",
          )
        }
      }
    }
  }

  fun selectCachedLiteRtModel(name: String) {
    _state.update {
      it.copy(
        activeLiteRtModelName = name,
        liteRtStatus = "LiteRT-LM aktiv: $name",
      )
    }
  }

  fun clearCachedLiteRtModels() {
    viewModelScope.launch {
      val deleted = liteRt.clearCachedModels()
      _state.update {
        it.copy(
          cachedLiteRtModels = emptyList(),
          activeLiteRtModelName = null,
          liteRtStatus = "$deleted gecachte Modelldatei(en) gelöscht.",
          lastDecision = "Lokaler LiteRT-LM Modell-Cache geleert.",
        )
      }
      refreshLocalModelCatalog()
    }
  }

  // ── v4.1.0 In-App Consent-Gated Local Model Downloader & Auto-Integration ──

  fun refreshLocalModelCatalog() {
    val inspected = modelDownloader.inspectCatalog()
    val cached = liteRt.listCachedModels()
    _state.update { st ->
      val activeDownloadIds = modelDownloadJobs.filterValues { it.isActive }.keys
      val merged = inspected.map { diskState ->
        if (diskState.modelId in activeDownloadIds) {
          st.localModelStates.firstOrNull { it.modelId == diskState.modelId } ?: diskState
        } else {
          diskState
        }
      }
      val activeName = st.activeLiteRtModelName
        ?.takeIf { name -> cached.any { it.name == name } }
        ?: cached.firstOrNull()?.name
      st.copy(
        localModelStates = merged,
        cachedLiteRtModels = cached,
        activeLiteRtModelName = activeName,
      )
    }
  }

  private fun updateSingleLocalModelState(updated: ModelDownloadState) {
    _state.update { st ->
      val next = st.localModelStates.map { if (it.modelId == updated.modelId) updated else it }
      val withAdded = if (next.any { it.modelId == updated.modelId }) next else next + updated
      st.copy(localModelStates = withAdded)
    }
  }

  fun startLocalModelDownload(modelId: String, consentConfirmed: Boolean) {
    val model = LocalModelCatalog.findById(modelId) ?: return
    if (!consentConfirmed) {
      val err = "Download erfordert deine ausdrückliche Freigabe."
      updateSingleLocalModelState(
        modelDownloader.inspectModel(model).copy(downloading = false, statusMessage = err, error = err),
      )
      _state.update { it.copy(lastDecision = err) }
      return
    }
    if (modelDownloadJobs[modelId]?.isActive == true) return

    val job = viewModelScope.launch {
      _state.update {
        it.copy(
          lastDecision = "Lade ${model.titleDe} (${LocalModelCatalog.formatSizeDe(model.expectedBytes)}) nach Freigabe…",
        )
      }
      try {
        val result = modelDownloader.downloadModel(
          model = model,
          userConsentConfirmed = true,
          onProgress = { progressState -> updateSingleLocalModelState(progressState) },
        )
        modelDownloadJobs.remove(modelId)
        if (result.isSuccess) {
          refreshLocalModelCatalog()
          when (model.kind) {
            LocalModelKind.LLM_LITERT -> {
              val cached = liteRt.listCachedModels()
              val localProfileId = if (model.id == "gemma-4-e2b") "local-gemma4-e2b" else "local-gemma4-e4b"
              val localModelRef = ModelSelectionRef(
                provider = ProviderKind.LOCAL,
                modelId = if (model.id == "gemma-4-e2b") "gemma-4-e2b-it" else "gemma-4-e4b-it",
                displayName = model.titleDe,
              )
              val nextRouting = _state.value.routing.copy(
                chatModel = localModelRef,
                visionModel = localModelRef,
                useRealtimeVoiceWhenAvailable = false,
              )
              providerPrefs.saveRoutingConfig(nextRouting)
              val successMsg = "✓ ${model.titleDe} heruntergeladen & automatisch eingebunden!"
              _state.update { st ->
                st.copy(
                  cachedLiteRtModels = cached,
                  activeLiteRtModelName = model.fileName,
                  selectedModelId = st.modelProfiles.firstOrNull { it.id == localProfileId }?.id ?: st.selectedModelId,
                  routing = nextRouting,
                  liteRtStatus = "LiteRT-LM bereit · Automatisch eingebunden: ${model.fileName}",
                  lastReply = successMsg,
                  lastDecision = successMsg,
                )
              }
            }
            LocalModelKind.FACE_ONNX -> {
              val ready = withContext(Dispatchers.IO) { faceRec.isSfaceReady() }
              val nPersons = db.listPersons().size
              val successMsg = "✓ ${model.titleDe} heruntergeladen & automatisch eingebunden!"
              _state.update {
                it.copy(
                  faceTrainingStatus = if (ready) {
                    "SFace-128D lokal bereit · $nPersons vertraute Person(en) aktiv."
                  } else {
                    "SFace-128D heruntergeladen – wird beim nächsten Scan geladen."
                  },
                  lastReply = successMsg,
                  lastDecision = successMsg,
                )
              }
            }
          }
        } else {
          val err = result.exceptionOrNull()?.message ?: "Download fehlgeschlagen."
          _state.update { it.copy(lastDecision = "Download-Fehler (${model.titleDe}): $err") }
        }
      } catch (_: CancellationException) {
        modelDownloadJobs.remove(modelId)
        val paused = modelDownloader.inspectModel(model)
        updateSingleLocalModelState(paused)
        _state.update { it.copy(lastDecision = "Download pausiert (${model.titleDe}) – kann jederzeit fortgesetzt werden.") }
      }
    }
    modelDownloadJobs[modelId] = job
  }

  fun cancelLocalModelDownload(modelId: String) {
    modelDownloadJobs.remove(modelId)?.cancel()
    val model = LocalModelCatalog.findById(modelId) ?: return
    updateSingleLocalModelState(modelDownloader.inspectModel(model))
    _state.update { it.copy(lastDecision = "Download abgebrochen/pausiert: ${model.titleDe}.") }
  }

  fun deleteLocalModel(modelId: String) {
    val model = LocalModelCatalog.findById(modelId) ?: return
    modelDownloadJobs.remove(modelId)?.cancel()
    viewModelScope.launch {
      withContext(Dispatchers.IO) {
        if (model.kind == LocalModelKind.LLM_LITERT && _state.value.activeLiteRtModelName == model.fileName) {
          liteRt.closeEngine()
        }
        modelDownloader.deleteModel(model)
      }
      refreshLocalModelCatalog()
      _state.update { st ->
        val cached = liteRt.listCachedModels()
        st.copy(
          cachedLiteRtModels = cached,
          activeLiteRtModelName = if (st.activeLiteRtModelName == model.fileName) cached.firstOrNull()?.name else st.activeLiteRtModelName,
          liteRtStatus = if (cached.isNotEmpty()) {
            "LiteRT-LM aktiv: ${cached.first().name} (${cached.first().sizeMb} MiB)"
          } else {
            "LiteRT-LM 0.21.0 bereit · Noch keine .litertlm-Datei geladen"
          },
          lastDecision = "Lokales Modell gelöscht: ${model.titleDe}.",
        )
      }
    }
  }

  fun activateLocalModel(modelId: String) {
    val model = LocalModelCatalog.findById(modelId) ?: return
    val inspected = modelDownloader.inspectModel(model)
    if (!inspected.installed) {
      _state.update { it.copy(lastDecision = "${model.titleDe} ist noch nicht heruntergeladen.") }
      return
    }
    when (model.kind) {
      LocalModelKind.LLM_LITERT -> {
        val cached = liteRt.listCachedModels()
        val localProfileId = if (model.id == "gemma-4-e2b") "local-gemma4-e2b" else "local-gemma4-e4b"
        val localModelRef = ModelSelectionRef(
          provider = ProviderKind.LOCAL,
          modelId = if (model.id == "gemma-4-e2b") "gemma-4-e2b-it" else "gemma-4-e4b-it",
          displayName = model.titleDe,
        )
        val nextRouting = _state.value.routing.copy(
          chatModel = localModelRef,
          visionModel = localModelRef,
          useRealtimeVoiceWhenAvailable = false,
        )
        providerPrefs.saveRoutingConfig(nextRouting)
        uiPrefs.edit().putBoolean("allow_cloud", false).apply()
        val msg = "✓ ${model.titleDe} als lokales KI-Modell aktiviert!"
        _state.update { st ->
          st.copy(
            allowCloud = false,
            cachedLiteRtModels = cached,
            activeLiteRtModelName = model.fileName,
            selectedModelId = st.modelProfiles.firstOrNull { it.id == localProfileId }?.id ?: st.selectedModelId,
            routing = nextRouting,
            liteRtStatus = "LiteRT-LM aktiv: ${model.fileName}",
            lastReply = msg,
            lastDecision = msg,
          )
        }
      }
      LocalModelKind.FACE_ONNX -> {
        viewModelScope.launch {
          val ready = withContext(Dispatchers.IO) { faceRec.isSfaceReady() }
          val msg = if (ready) {
            "✓ ${model.titleDe} aktiv & bereit (100 % lokal)!"
          } else {
            "SFace-Modell konnte nicht initialisiert werden."
          }
          _state.update {
            it.copy(
              faceTrainingStatus = msg,
              lastReply = msg,
              lastDecision = msg,
            )
          }
        }
      }
    }
  }

  // ── Built-in Pollen Microduck Skills, Head/Drive Teleop & Offline Gemma 4 Vision ──

  private fun animateLiveBeakQuack() {
    if (!webRtcController.isDataChannelOpen) return
    viewModelScope.launch {
      dispatchRpc("robot.mouth", mapOf("open" to 0.9), continuousNotify = true)
      delay(450L)
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
      delay(150L)
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
    }
  }

  private fun setFlashlight(on: Boolean) {
    val params: Map<String, Any> = if (on) {
      mapOf("on" to true, "toggle" to false, "color" to "cyan")
    } else {
      mapOf("on" to false, "toggle" to false)
    }
    val reply = if (on) "Gesichtslicht eingeschaltet!" else "Gesichtslicht ausgeschaltet."
    _state.update {
      it.copy(
        flashlightOn = on,
        lastTeleopLine = "robot.flashlight $params",
        lastReply = reply,
        lastDecision = "Gesichtslicht (${if (on) "an" else "aus"}): $reply",
      )
    }
    dispatchRpc("robot.flashlight", params) { ok, info ->
      if (!ok) {
        _state.update {
          it.copy(
            flashlightOn = !on,
            lastReply = "Gesichtslicht fehlgeschlagen: $info",
            lastDecision = "Hinweis (robot.flashlight): $info",
          )
        }
      }
    }
  }

  private suspend fun executeRoutineAction(action: String) {
    when (action) {
      "head_tilt" -> {
        curNeckPitch = -0.14f
        curHeadPitch = -0.34f
        curHeadRoll = 0.28f
        sendCurrentHeadPose()
      }
      "nod" -> {
        val saved = curHeadPitch.coerceAtMost(-0.22f)
        curHeadPitch = 0.18f
        sendCurrentHeadPose()
        delay(260L)
        curHeadPitch = saved
        sendCurrentHeadPose()
      }
      "shake_no" -> {
        val savedYaw = curHeadYaw
        curHeadYaw = 0.35f
        sendCurrentHeadPose()
        delay(220L)
        curHeadYaw = -0.35f
        sendCurrentHeadPose()
        delay(220L)
        curHeadYaw = savedYaw
        sendCurrentHeadPose()
      }
      "look_left" -> {
        curNeckPitch = -0.10f
        curHeadPitch = -0.25f
        curHeadYaw = 0.50f
        curHeadRoll = 0.0f
        sendCurrentHeadPose()
      }
      "look_right" -> {
        curNeckPitch = -0.10f
        curHeadPitch = -0.25f
        curHeadYaw = -0.50f
        curHeadRoll = 0.0f
        sendCurrentHeadPose()
      }
      "look_center" -> {
        curNeckPitch = -0.12f
        curHeadPitch = -0.30f
        curHeadYaw = 0.0f
        curHeadRoll = 0.0f
        sendCurrentHeadPose()
      }
      "quack" -> {
        animateLiveBeakQuack()
        dispatchRpc("robot.sound", mapOf("tag" to "chirp"))
      }
      "happy" -> dispatchRpc("robot.sound", mapOf("tag" to "greet"))
      "curious" -> {
        curNeckPitch = -0.12f
        curHeadPitch = -0.32f
        curHeadYaw = 0.0f
        curHeadRoll = 0.28f
        sendCurrentHeadPose()
        dispatchRpc("robot.sound", mapOf("tag" to "inquire"))
      }
    }
  }

  fun stopPlayModes() {
    if (_state.value.liveDuckConnected) {
      dispatchRpc("robot.laserTrack", mapOf("active" to false), surfaceErrors = false)
      dispatchRpc("robot.soccer", mapOf("active" to false, "autonomous" to false), surfaceErrors = false)
      dispatchRpc("robot.autonomous", mapOf("active" to false), surfaceErrors = false)
      dispatchRpc("robot.theremin", mapOf("active" to false), surfaceErrors = false)
    }
    _state.update {
      it.copy(
        activePlayMode = "Kein Spielmodus aktiv",
        lastTeleopLine = "Spielmodi beendet",
        lastReply = "Alle Spielmodi beendet.",
        lastDecision = "Spielmodi beendet.",
      )
    }
  }

  fun triggerBuiltinSkill(skill: String) {
    val needsLevel3 = skill in setOf("laser", "soccer", "soccer_auto", "autonomous", "sit_toggle", "wake_motors")
    val needsLevel2 = skill in setOf("head_tilt", "nod", "theremin")

    // Toggleable play modes: allow stopping an active mode immediately without safety block
    val playModeSpec: Quad<String, String, Map<String, Any>, String>? = when (skill) {
      "theremin" -> Quad("Theremin aktiv", "robot.theremin", mapOf("active" to true), "Theremin-Modus gestartet! Beweg deine Hand vor meinem Kopf.")
      "laser" -> Quad("Laser-Verfolgung", "robot.laserTrack", mapOf("active" to true), "Laser-Verfolgung aktiv! Ich halte Ausschau nach dem Punkt.")
      "soccer" -> Quad("Fußball (Hand)", "robot.soccer", mapOf("active" to true, "autonomous" to false), "Fußballmodus (Handsteuerung) gestartet!")
      "soccer_auto" -> Quad("Fußball (Auto)", "robot.soccer", mapOf("active" to true, "autonomous" to true), "Autonomer Fußball gestartet — wo ist der Ball?")
      "autonomous" -> Quad("Autonom erkunden", "robot.autonomous", mapOf("active" to true), "Erkundungsmodus (autod) aktiv. Sag jederzeit Stopp!")
      else -> null
    }
    if (playModeSpec != null && _state.value.activePlayMode == playModeSpec.first) {
      stopPlayModes()
      return
    }

    if (skill == "wake_motors" && safety.operatingLevel.level >= OperatingLevel.SUPERVISED_PLAY.level) {
      priorityArbiter.clearEmergencyStop()
    }
    val requiredLevel = when {
      needsLevel3 -> OperatingLevel.SUPERVISED_PLAY
      needsLevel2 -> OperatingLevel.SEATED_COMPANION
      else -> null
    }
    if (requiredLevel != null) {
      val blockReason = checkMotionAllowed(requiredLevel, ControlPriority.EXPLICIT_SKILL, "Skill „$skill“")
      if (blockReason != null) {
        _state.update { it.copy(lastReply = blockReason, lastDecision = "Sicherheits-Sperre: $blockReason") }
        return
      }
    }

    if (playModeSpec != null) {
      val (modeLabel, rpcMethod, paramsMap, reply) = playModeSpec
      _state.update {
        it.copy(
          activePlayMode = modeLabel,
          lastTeleopLine = "$rpcMethod $paramsMap",
          lastReply = reply,
          lastDecision = "Spielmodus ($rpcMethod): $reply",
        )
      }
      if (!_state.value.liveDuckConnected) {
        simTransport.sendRpc(rpcMethod, paramsMap)
        return
      }
      viewModelScope.launch {
        if (skill != "laser") wifiLane.call("robot.laserTrack", JSONObject().put("active", false))
        if (skill != "soccer" && skill != "soccer_auto") wifiLane.call("robot.soccer", JSONObject().put("active", false).put("autonomous", false))
        if (skill != "autonomous") wifiLane.call("robot.autonomous", JSONObject().put("active", false))
        if (skill != "theremin") wifiLane.call("robot.theremin", JSONObject().put("active", false))

        val paramsJson = JSONObject()
        for ((k, v) in paramsMap) paramsJson.put(k, v)
        val res = wifiLane.call(rpcMethod, paramsJson)
        val body = res.getOrNull()
        val refused = res.isFailure || (body?.optBoolean("accepted", true) == false)
        if (refused) {
          val reason = if (res.isFailure) {
            res.exceptionOrNull()?.message ?: "RPC fehlgeschlagen"
          } else {
            body?.optString("reason")?.ifBlank { body.optString("message") }?.ifBlank { "Von der Ente abgelehnt" }
              ?: "Von der Ente abgelehnt"
          }
          _state.update {
            it.copy(
              activePlayMode = "Kein Spielmodus aktiv",
              lastReply = "Spielmodus „$modeLabel“ abgelehnt: $reason",
              lastDecision = "Spielmodus abgelehnt ($rpcMethod): $reason",
            )
          }
        }
      }
      return
    }

    when (skill) {
      "flashlight" -> {
        setFlashlight(!_state.value.flashlightOn)
        return
      }
      "wake_motors" -> {
        val reply = "Motoren & Lauf-Policy aktiviert – ich stehe auf und kann gehen!"
        _state.update {
          it.copy(
            activePlayMode = "Bereit (Stufe 3 · Laufen aktiv)",
            lastTeleopLine = "ensureWalkPolicyEnabled(forceInit=true)",
            lastReply = reply,
            lastDecision = "Eingebaute Fähigkeit (wake_motors): $reply",
          )
        }
        viewModelScope.launch {
          val ok = ensureWalkPolicyEnabled(forceInit = true)
          if (_state.value.liveDuckConnected) refreshRealTelemetryOnce()
          if (!ok) {
            val err = "Lauf-Policy konnte nicht aktiviert werden (prüfe Verbindung/Haltung)."
            _state.update { it.copy(lastReply = err, lastDecision = err) }
          }
        }
        return
      }
      "nod" -> {
        val reply = "*nickt zustimmend*"
        _state.update {
          it.copy(
            lastTeleopLine = "robot.head nod",
            lastReply = reply,
            lastDecision = "Eingebaute Fähigkeit (nod): $reply",
          )
        }
        viewModelScope.launch {
          val saved = curHeadPitch.coerceAtMost(-0.22f)
          curHeadPitch = 0.18f
          sendCurrentHeadPose()
          delay(260L)
          curHeadPitch = saved
          sendCurrentHeadPose()
        }
        return
      }
      "head_tilt" -> {
        curNeckPitch = -0.14f
        curHeadPitch = -0.34f
        curHeadRoll = 0.28f
        sendCurrentHeadPose()
        val reply = "*legt den Kopf schief*"
        _state.update {
          it.copy(
            lastTeleopLine = "robot.head tilt (roll=0.28)",
            lastReply = reply,
            lastDecision = "Eingebaute Fähigkeit (head_tilt): $reply",
          )
        }
        return
      }
      "quack" -> {
        if (!_state.value.liveDuckConnected) {
          val simMsg = "Quak! (Simulation – verbinde deine Ente für echten Entenlaut)"
          _state.update {
            it.copy(
              lastTeleopLine = "robot.sound {tag=chirp} (Simulation)",
              lastReply = simMsg,
              lastDecision = "Eingebaute Fähigkeit (quack): $simMsg",
            )
          }
          return
        }
        animateLiveBeakQuack()
        dispatchRpc("robot.sound", mapOf("tag" to "chirp"))
        _state.update {
          it.copy(
            lastTeleopLine = "robot.sound {tag=chirp}",
            lastReply = "Quak! (Entenlaut)",
            lastDecision = "Eingebaute Fähigkeit (robot.sound): Quak! (Entenlaut)",
          )
        }
        return
      }
    }

    val (rpcMethod, params, reply, modeLabel) = when (skill) {
      "happy" -> Quad("robot.sound", mapOf("tag" to "greet"), "Juhu! *freut sich*", _state.value.activePlayMode)
      "curious" -> Quad("robot.sound", mapOf("tag" to "inquire"), "Oh, spannend! *legt den Kopf neugierig schief*", _state.value.activePlayMode)
      else -> Quad("robot.do", mapOf("skill" to skill), "Fähigkeit „$skill“ ausgelöst.", _state.value.activePlayMode)
    }
    dispatchRpc(rpcMethod, params, continuousNotify = false) { ok, info ->
      if (!ok) {
        _state.update { it.copy(lastDecision = "Hinweis ($rpcMethod): $info", lastReply = "Hinweis ($rpcMethod): $info") }
      }
    }
    _state.update {
      it.copy(
        activePlayMode = modeLabel,
        lastTeleopLine = "$rpcMethod $params",
        lastReply = reply,
        lastDecision = "Eingebaute Fähigkeit ($rpcMethod): $reply",
      )
    }
  }

  fun sendHeadSteer(pitch: Float, yaw: Float) {
    val blockReason = checkMotionAllowed(OperatingLevel.SEATED_COMPANION, ControlPriority.MANUAL_USER, "Kopfsteuerung")
    if (blockReason != null) {
      _state.update { it.copy(lastReply = blockReason, lastDecision = blockReason) }
      return
    }
    priorityArbiter.claim(ControlPriority.MANUAL_USER)
    curHeadPitch = pitch.coerceIn(-0.80f, 0.50f)
    curNeckPitch = (curHeadPitch * 0.35f).coerceIn(-0.28f, 0.20f)
    curHeadYaw = yaw.coerceIn(-0.90f, 0.90f)
    curHeadRoll = 0.0f
    val params = mapOf(
      "neck_pitch" to curNeckPitch.toDouble(),
      "head_pitch" to curHeadPitch.toDouble(),
      "head_yaw" to curHeadYaw.toDouble(),
      "head_roll" to 0.0,
    )
    dispatchRpc("robot.head", params, continuousNotify = true)
    _state.update {
      it.copy(
        lastTeleopLine = "robot.head pitch=%.2f yaw=%.2f".format(curHeadPitch, curHeadYaw),
        lastDecision = "Kopfsteuerung: pitch=%.2f, yaw=%.2f".format(curHeadPitch, curHeadYaw),
      )
    }
  }

  /**
   * Ensures Pollen's walking policy is actually enabled before any `robot.move` command!
   * CRITICAL: `duck-ipc-proto::EnableParams` uses `{"on": true, "toggle": false}` with `deny_unknown_fields`.
   */
  private suspend fun ensureWalkPolicyEnabled(forceInit: Boolean = false): Boolean {
    if (!_state.value.liveDuckConnected) return true
    val policies = wifiLane.call("robot.policies").getOrNull()
    val sitting = if (policies != null && policies.has("sitting") && !policies.isNull("sitting")) {
      policies.optBoolean("sitting")
    } else {
      liveTelemetry.posture == Posture.SITTING
    }
    if (sitting) {
      wifiLane.call("robot.do", JSONObject().put("skill", "sit_toggle"))
      delay(1_200L)
    } else if (forceInit || !liveTelemetry.motorsEnabled) {
      wifiLane.call("robot.init")
      delay(1_100L)
    }
    wifiLane.call("robot.setMode", JSONObject().put("mode", "walk"))
    val res = wifiLane.call("robot.enable", JSONObject().put("on", true).put("toggle", false))
    if (res.isSuccess && res.getOrNull()?.optBoolean("accepted", true) != false) {
      policyDriving = true
      delay(300L)
      return true
    }
    return false
  }

  /**
   * Streams `robot.move` at ~16 Hz (60 ms) with Pollen's official `START_KICK_S = 600 ms` at `0.28 m/s`
   * (`autod/src/brain.rs:248`: below 0.14 m/s the walking gait stays stationary from standstill!).
   */
  private suspend fun executeWalkBurst(
    vx: Double,
    vyaw: Double,
    durationMs: Long,
    useStartKick: Boolean = true,
  ) {
    val startMs = System.currentTimeMillis()
    val signVx = when {
      vx > 0.01 -> 1.0
      vx < -0.01 -> -1.0
      else -> 0.0
    }
    while (System.currentTimeMillis() - startMs < durationMs) {
      val elapsed = System.currentTimeMillis() - startMs
      val block = activeTelemetry().safetyBlockReason(System.currentTimeMillis())
      if (block != null || safety.operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) {
        dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true)
        return
      }
      val effVx = when {
        signVx == 0.0 -> 0.0
        useStartKick && elapsed < 600L -> signVx * 0.28
        else -> signVx * kotlin.math.max(kotlin.math.abs(vx), 0.18).coerceAtMost(0.30)
      }
      dispatchRpc("robot.move", mapOf("vx" to effVx, "vy" to 0.0, "vyaw" to vyaw.coerceIn(-0.95, 0.95)), continuousNotify = true)
      delay(60L)
    }
    dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true)
  }

  /**
   * Deterministic parser for natural German self-movement & visual target navigation:
   * - "Geh auf den Christbaum zu" / "Geh zum Christbaum" / "Lauf zur Couch" / "Such das Häferl"
   * - "Komm her" / "Komm zu mir"
   * - "Geh vorwärts" / "Geh zurück" / "Dreh dich nach links/rechts/um" / "Beweg dich selbst"
   */
  private fun handleMovementOrNavigationUtterance(norm: String): Boolean {
    // 1. Approach user
    if (Regex("""\b(komm\s+her|komm\s+zu\s+mir|komm\s+mal\s+her|komm\s+rüber)\b""").containsMatchIn(norm)) {
      startVisualSearchAndApproach(targetLabel = "Person", walkToTarget = true, isPersonSearch = true)
      return true
    }

    // 2. Direct supervised walking & turning commands (Stufe 3!)
    when {
      Regex("""\b(geh(?:e)?|lauf(?:e)?|watschel(?:e)?)\s+(ein\s+stück\s+|ein\s+paar\s+schritte\s+)?(vorwärts|nach\s+vorne|vor|geradeaus|los)\b""").containsMatchIn(norm) -> {
        startSupervisedWalkCommand("vorwärts", vx = 0.24, vyaw = 0.0, durationMs = 1_700L)
        return true
      }
      Regex("""\b(geh(?:e)?|lauf(?:e)?)\s+(ein\s+stück\s+)?(zurück|rückwärts|nach\s+hinten)\b""").containsMatchIn(norm) -> {
        startSupervisedWalkCommand("zurück", vx = -0.20, vyaw = 0.0, durationMs = 1_200L)
        return true
      }
      Regex("""\b(dreh(?:e)?\s+dich\s+(?:nach\s+)?links|nach\s+links\s+drehen|links\s+drehen)\b""").containsMatchIn(norm) -> {
        startSupervisedWalkCommand("nach links", vx = 0.0, vyaw = 0.85, durationMs = 1_100L)
        return true
      }
      Regex("""\b(dreh(?:e)?\s+dich\s+(?:nach\s+)?rechts|nach\s+rechts\s+drehen|rechts\s+drehen)\b""").containsMatchIn(norm) -> {
        startSupervisedWalkCommand("nach rechts", vx = 0.0, vyaw = -0.85, durationMs = 1_100L)
        return true
      }
      Regex("""\b(dreh(?:e)?\s+dich\s+um|umdrehen)\b""").containsMatchIn(norm) -> {
        startSupervisedWalkCommand("einmal um", vx = 0.0, vyaw = 0.90, durationMs = 2_000L)
        return true
      }
      Regex("""\b(beweg(?:e)?\s+dich\s+selbst|erkunde\s+das\s+zimmer|lauf(?:e)?\s+selbst\s+herum)\b""").containsMatchIn(norm) -> {
        triggerBuiltinSkill("autonomous")
        return true
      }
    }

    // 3. Natural German visual target walk-to & search:
    //    "geh auf den christbaum zu", "geh zum christbaum", "lauf in richtung sofa", "such den ball", "wo ist das häferl"
    val goAufMatch = Regex("""\b(geh(?:e)?|lauf(?:e)?|watschel(?:e)?|beweg(?:e)?\s+dich)\s+(?:mal\s+|bitte\s+)?(?:auf\s+(?:den|die|das|einen|eine|mein|meine)?\s*|in\s+richtung\s+(?:des|der|von)?\s*|richtung\s+|zum\s+|zur\s+|zu\s+(?:dem|der|meinem|meiner)?\s*|ans\s+|an\s+(?:den|die|das)\s+)([a-zäöüß0-9\-\s]{2,36})""").find(norm)
    if (goAufMatch != null) {
      val cleaned = goAufMatch.groupValues[2]
        .replace(Regex("""\b(zu|hin|rüber|bitte|mal|jetzt|dort|da)\b"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
      if (cleaned.length >= 2 && cleaned !in setOf("vorwärts", "zurück", "rückwärts", "links", "rechts")) {
        val target = cleaned.replaceFirstChar { it.uppercase() }
        startVisualSearchAndApproach(targetLabel = target, walkToTarget = true, isPersonSearch = false)
        return true
      }
    }

    val searchMatch = Regex("""\b(?:such(?:e)?\s+(?:mal\s+|bitte\s+)?(?:den|die|das|mein|meine|einen|eine)?\s*|wo\s+ist\s+(?:denn\s+)?(?:der|die|das|mein|meine)?\s*)([a-zäöüß0-9\-\s]{2,32})""").find(norm)
    if (searchMatch != null) {
      val cleaned = searchMatch.groupValues[1]
        .replace(Regex("""\b(bitte|mal|jetzt|hier|da)\b"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
      if (cleaned.length >= 2) {
        val target = cleaned.replaceFirstChar { it.uppercase() }
        startVisualSearchAndApproach(targetLabel = target, walkToTarget = false, isPersonSearch = false)
        return true
      }
    }
    return false
  }

  private fun startSupervisedWalkCommand(labelDe: String, vx: Double, vyaw: Double, durationMs: Long) {
    if (safety.operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) {
      val msg = "Für „$labelDe“ gehen schalte mich bitte erst auf Stufe 3 (freie Bodenfläche & Gamepad)."
      _state.update { it.copy(lastReply = msg, lastDecision = msg) }
      if (!_state.value.liveConnected) speakReplyWithBeak(msg)
      return
    }
    visualTaskJob?.cancel()
    visualTaskJob = viewModelScope.launch {
      val startMsg = "Okay, ich bewege mich $labelDe!"
      _state.update { it.copy(lastReply = startMsg, lastTeleopLine = "Walk $labelDe (vx=$vx, vyaw=$vyaw)", lastDecision = "Echte Bewegung gestartet: $labelDe") }
      if (!_state.value.liveConnected) speakReplyWithBeak(startMsg)
      ensureWalkPolicyEnabled()
      executeWalkBurst(vx = vx, vyaw = vyaw, durationMs = durationMs, useStartKick = vx != 0.0)
      _state.update { it.copy(lastTeleopLine = "robot.move STOP (fertig)", lastDecision = "Bewegung $labelDe abgeschlossen.") }
    }
  }

  fun sendDriveSteer(vx: Float, vyaw: Float) {
    if (vx == 0f && vyaw == 0f) {
      driveKeepAliveJob?.cancel()
      driveKeepAliveJob = null
      driveWalkingStartMs = 0L
      priorityArbiter.release(ControlPriority.MANUAL_USER)
      dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true)
      _state.update { it.copy(lastTeleopLine = "robot.move STOP (0,0,0)", lastDecision = "Fahrt gestoppt (Deadman-Null).") }
      return
    }
    val blockReason = checkMotionAllowed(OperatingLevel.SUPERVISED_PLAY, ControlPriority.MANUAL_USER, "Fahren/Drehen")
    if (blockReason != null) {
      _state.update { it.copy(lastReply = blockReason, lastDecision = blockReason) }
      return
    }
    priorityArbiter.claim(ControlPriority.MANUAL_USER)
    // Map stick deflection above Pollen's MIN_WALK_VX (0.15 m/s) with 0.6 s start kick at 0.28 m/s!
    val now = System.currentTimeMillis()
    if (driveWalkingStartMs == 0L) driveWalkingStartMs = now
    val needKick = kotlin.math.abs(vx) > 0.04f && (now - driveWalkingStartMs) < 600L
    val mappedVx = when {
      kotlin.math.abs(vx) < 0.04f -> 0.0
      needKick -> if (vx > 0f) 0.28 else -0.24
      else -> (if (vx > 0f) 1.0 else -1.0) * (0.17 + kotlin.math.abs(vx).coerceAtMost(0.30f) * 0.43).coerceIn(0.17, 0.30)
    }
    val mappedVyaw = vyaw.toDouble().coerceIn(-0.95, 0.95)

    // Continuous 60 ms keep-alive while thumb stays held on Atari joystick (stops immediately on release!)
    driveKeepAliveJob?.cancel()
    driveKeepAliveJob = viewModelScope.launch {
      if (_state.value.liveDuckConnected && (!policyDriving || !liveTelemetry.motorsEnabled)) {
        ensureWalkPolicyEnabled()
      }
      while (isActive && safety.operatingLevel.level >= OperatingLevel.SUPERVISED_PLAY.level) {
        val elapsed = System.currentTimeMillis() - driveWalkingStartMs
        val sendVx = if (kotlin.math.abs(vx) > 0.04f && elapsed < 600L) {
          if (vx > 0f) 0.28 else -0.24
        } else {
          mappedVx
        }
        dispatchRpc("robot.move", mapOf("vx" to sendVx, "vy" to 0.0, "vyaw" to mappedVyaw), continuousNotify = true)
        delay(60L)
      }
    }
    _state.update {
      it.copy(
        lastTeleopLine = "robot.move vx=%.2f vyaw=%.2f".format(mappedVx, mappedVyaw),
        lastDecision = "Direktsteuerung: vx=%.2f m/s, vyaw=%.2f rad/s".format(mappedVx, mappedVyaw),
      )
    }
  }

  private data class VisionCallOutcome(
    val ok: Boolean,
    val reply: String,
    val decisionLine: String,
  )

  private fun isVisionSlotReady(cur: MicroduckUiState): Pair<Boolean, String> {
    val target = cur.routing.visionModel
    if (target.provider == ProviderKind.LOCAL) {
      val cachedFile = cur.cachedLiteRtModels.firstOrNull { it.name == target.modelId }
        ?: cur.cachedLiteRtModels.firstOrNull { it.name == cur.activeLiteRtModelName }
        ?: cur.cachedLiteRtModels.firstOrNull()
      return if (cachedFile != null) {
        true to cachedFile.name
      } else {
        false to "Noch keine lokale Gemma-4-.litertlm-Datei im Cache (oder wähle unter KI-Modell & Cloud ein anderes Vision-Modell)."
      }
    }
    if (target.isCloud && !cur.allowCloud) {
      return false to "Offline-Schutz aktiv: Für Vision über ${target.provider.labelDe} bitte zuerst Cloud erlauben oder lokales Vision-Modell wählen."
    }
    if (target.provider.requiresApiKey && creds.loadApiKey(target.provider.code).isNullOrBlank()) {
      return false to "Kein API-Key für Vision-Anbieter ${target.provider.labelDe} im Keystore gespeichert."
    }
    return true to target.displayName
  }

  private suspend fun invokeVisionModel(
    jpg: ByteArray,
    systemPrompt: String,
    question: String,
    maxOutputTokens: Int = 220,
    onDelta: ((String) -> Unit)? = null,
  ): VisionCallOutcome {
    val cur = _state.value
    val target = cur.routing.visionModel
    if (target.provider == ProviderKind.LOCAL) {
      val cachedFile = cur.cachedLiteRtModels.firstOrNull { it.name == target.modelId }
        ?: cur.cachedLiteRtModels.firstOrNull { it.name == cur.activeLiteRtModelName }
        ?: cur.cachedLiteRtModels.firstOrNull()
      if (cachedFile == null) {
        val msg = "Noch keine lokale Gemma-4-.litertlm-Datei im Cache."
        return VisionCallOutcome(false, msg, msg)
      }
      val res = liteRt.generate(cachedFile.file, systemPrompt, question, imageJpegBytes = jpg, onDelta = { partial -> onDelta?.invoke(partial) })
      return VisionCallOutcome(
        ok = res.ok,
        reply = res.reply,
        decisionLine = "Lokal-Vision (${res.backendUsed}, ${res.modelName}): TTFT ${res.ttftMs} ms, Gesamt ${res.totalMs} ms",
      )
    }

    val cfg = cur.providerConfigs[target.provider] ?: ProviderConfig(provider = target.provider)
    val key = creds.loadApiKey(target.provider.code)
    val res = ProviderRegistryClient.invoke(
      config = cfg,
      target = target,
      apiKey = key,
      allowCloud = cur.allowCloud,
      systemPrompt = systemPrompt,
      userText = question,
      imageJpegBytes = jpg,
      maxOutputTokens = maxOutputTokens,
    )
    return VisionCallOutcome(
      ok = res.ok,
      reply = res.reply,
      decisionLine = "Vision (${target.provider.labelDe} · ${target.modelId}, ${res.latencyMs} ms)",
    )
  }

  fun askGemmaVisionOnJpegBytes(
    jpg: ByteArray,
    question: String = "Was siehst du gerade durch deine Enten-Kamera? Beschreibe es kurz, freundlich und auf klarem Hochdeutsch.",
  ) {
    val cur = _state.value
    val (ready, readyInfo) = isVisionSlotReady(cur)
    if (!ready) {
      _state.update { it.copy(lastReply = readyInfo, lastDecision = readyInfo) }
      return
    }
    _state.update { it.copy(lastReply = "Schau mir das Live-Kamerabild mit $readyInfo an…") }
    triggerThinkingBridge(isVisual = true)
    viewModelScope.launch {
      val res = invokeVisionModel(jpg, buildDuckSystemPrompt(), question) { partial ->
        _state.update { it.copy(lastReply = partial) }
      }
      straightenHeadAfterThinking()
      _state.update {
        it.copy(
          lastReply = res.reply,
          lastDecision = res.decisionLine,
        )
      }
      if (res.ok) speakReplyWithBeak(res.reply)
    }
  }

  private suspend fun captureLiveFrameSuspend(purpose: String, timeoutMs: Long = 4_000L): ByteArray? {
    if (!_state.value.mediaConnected) return null
    val waiter = CompletableDeferred<ByteArray?>()
    pendingFrameWaiter = waiter
    val triggered = webRtcController.captureFrame(purpose)
    if (!triggered) {
      pendingFrameWaiter = null
      return null
    }
    return withTimeoutOrNull(timeoutMs) { waiter.await() }.also {
      if (pendingFrameWaiter === waiter) pendingFrameWaiter = null
    }
  }

  /** Learns a new object directly from the duck's live camera + stores visual description & location in SQLite. */
  private fun learnObjectFromLiveCamera(label: String) {
    visualTaskJob?.cancel()
    visualTaskJob = viewModelScope.launch {
      val cur = _state.value
      var visualNote = "gesehen"
      if (cur.mediaConnected) {
        val jpg = captureLiveFrameSuspend("vision")
        val (ready, _) = isVisionSlotReady(cur)
        if (jpg != null && ready) {
          val res = invokeVisionModel(
            jpg = jpg,
            systemPrompt = "Beschreibe kurz Farbe und Form des gezeigten Objekts „$label“ in maximal 8 Wörtern auf Deutsch.",
            question = "Was genau ist „$label“ auf dem Bild?",
            maxOutputTokens = 64,
          )
          if (res.ok && res.reply.isNotBlank()) {
            visualNote = res.reply.trim().take(60)
          }
        }
      }
      val id = "obj-${SafetyParser.normalize(label).replace(" ", "-")}"
      db.upsertObject(id, label, visualNote, listOf(listOf(0.5, 0.5, 0.5)))
      val reply = "Gemerkt! Ich habe „$label“ ($visualNote) in meinem Gedächtnis gespeichert."
      _state.update {
        it.copy(
          objects = db.listObjects(),
          lastReply = reply,
          lastDecision = "Objekt über Sprache & Kamera gelernt: $label ($visualNote)",
        )
      }
      speakReplyWithBeak(reply)
    }
  }

  /**
   * Supervised Visual Search & Approach ("Geh zum Christbaum", "Such mein Häferl", "Komm her"):
   *  - Uses spatial memory first (checks direction where the object was last learned/found!).
   *  - Scans head angles (Stufe 2+) with live camera + configured Vision-Slot (or SFace for known persons).
   *  - Saves discovered location in memory (Mitlernen!).
   *  - Walks gently step-by-step ONLY in Stufe 3 (SUPERVISED_PLAY) with visual feedback each step + deadman stop!
   */
  private fun startVisualSearchAndApproach(targetLabel: String, walkToTarget: Boolean, isPersonSearch: Boolean) {
    visualTaskJob?.cancel()
    val cur = _state.value
    if (!cur.mediaConnected) {
      val msg = "Für die Suche nach „$targetLabel“ brauche ich meine Live-Kamera – bitte verbinde mich kurz im WLAN."
      _state.update { it.copy(lastReply = msg, lastDecision = msg) }
      speakReplyWithBeak(msg)
      return
    }
    val (visionReady, visionErr) = isVisionSlotReady(cur)
    if (!isPersonSearch && !visionReady) {
      _state.update { it.copy(lastReply = visionErr, lastDecision = visionErr) }
      speakReplyWithBeak(visionErr)
      return
    }

    visualTaskJob = viewModelScope.launch {
      val startMsg = if (isPersonSearch) "Ich suche dich gerade…" else "Ich halte Ausschau nach „$targetLabel“…"
      _state.update { it.copy(lastReply = startMsg, lastDecision = "Visuelle Suche gestartet: $targetLabel (walk=$walkToTarget)") }
      speakReplyWithBeak(startMsg)

      // Check spatial memory first: did we already learn which side this object was on?
      val remembered = db.listObjects().firstOrNull {
        SafetyParser.normalize(it.label).contains(SafetyParser.normalize(targetLabel))
      }
      val preferredDir = remembered?.category?.lowercase().orEmpty()
      val baseAngles = listOf("mitte" to 0.0f, "links" to 0.55f, "rechts" to -0.55f)
      val scanAngles = if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
        baseAngles.sortedByDescending { (name, _) -> if (preferredDir.contains(name)) 1 else 0 }
      } else {
        listOf("mitte" to 0.0f)
      }

      var foundDir: String? = null
      var foundYaw = 0.0f
      var alreadyNear = false
      var foundDesc = ""

      for ((dirName, yaw) in scanAngles) {
        if (!isActive) return@launch
        if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
          curNeckPitch = -0.12f
          curHeadPitch = -0.28f
          curHeadYaw = yaw
          curHeadRoll = 0f
          sendCurrentHeadPose()
          delay(650L)
        }
        val jpg = captureLiveFrameSuspend(if (isPersonSearch) "face" else "vision") ?: continue

        if (isPersonSearch) {
          val profiles = db.loadConsentedPersonVectors()
          val fRes = faceRec.recognizeFromJpegBytes(jpg, profiles, enabled = true, guestMode = false)
          if (fRes.status == "recognized" || fRes.status == "uncertain") {
            foundDir = dirName
            foundYaw = yaw
            foundDesc = fRes.personName ?: targetLabel
            break
          }
        } else {
          val q = "Siehst du auf diesem Bild „$targetLabel“? Antworte NUR exakt in diesem Format: SIEHT: JA oder NEIN | RICHTUNG: LINKS oder MITTE oder RECHTS | NAH: JA oder NEIN"
          val vRes = invokeVisionModel(jpg, "Du bist eine präzise visuelle Objekterkennung.", q, maxOutputTokens = 64)
          val upper = vRes.reply.uppercase()
          if (upper.contains("SIEHT: JA") || (upper.contains("JA") && !upper.contains("SIEHT: NEIN") && !upper.startsWith("NEIN"))) {
            foundDir = when {
              upper.contains("LINKS") -> "links"
              upper.contains("RECHTS") -> "rechts"
              else -> dirName
            }
            foundYaw = yaw
            alreadyNear = upper.contains("NAH: JA")
            foundDesc = "zuletzt $foundDir gesehen"
            break
          }
        }
      }

      if (foundDir == null) {
        if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
          curNeckPitch = -0.15f
          curHeadPitch = -0.35f
          curHeadYaw = 0f
          curHeadRoll = 0f
          sendCurrentHeadPose()
        }
        val notFound = "Ich konnte „$targetLabel“ gerade nirgends sehen. Zeig es mir gerne kurz und sag „Das ist $targetLabel, merk dir das“!"
        _state.update { it.copy(lastReply = notFound, lastDecision = "Visuelle Suche: $targetLabel nicht im Sichtfeld.") }
        speakReplyWithBeak(notFound)
        return@launch
      }

      // Mitlernen: remember discovered object & spatial direction in SQLite!
      if (!isPersonSearch) {
        val id = "obj-${SafetyParser.normalize(targetLabel).replace(" ", "-")}"
        db.upsertObject(id, targetLabel, "gefunden: $foundDir", listOf(listOf(foundYaw.toDouble(), 0.0, 1.0)))
        _state.update { it.copy(objects = db.listObjects()) }
      }

      if (!walkToTarget) {
        val msg = "Ich habe „$targetLabel“ $foundDir gesehen und mir den Platz gemerkt!"
        _state.update { it.copy(lastReply = msg, lastDecision = "Visuelle Suche erfolgreich ($foundDir, gespeichert).") }
        speakReplyWithBeak(msg)
        return@launch
      }

      if (safety.operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) {
        val msg = "Ich habe „$targetLabel“ $foundDir gefunden und schaue schon hin! Für das Hinlaufen schalte mich bitte auf Stufe 3 (freie Bodenfläche & Gamepad)."
        _state.update { it.copy(lastReply = msg, lastDecision = "Gefunden ($foundDir), Gehen in Stufe ${safety.operatingLevel.level} gesperrt.") }
        speakReplyWithBeak(msg)
        return@launch
      }

      if (alreadyNear) {
        val msg = "Ich bin schon ganz nah bei „$targetLabel“!"
        _state.update { it.copy(lastReply = msg, lastDecision = "Ziel bereits nah.") }
        speakReplyWithBeak(msg)
        return@launch
      }

      val goMsg = "Hab „$targetLabel“ $foundDir gesehen — ich aktiviere meine Beine und gehe vorsichtig hin!"
      _state.update { it.copy(lastReply = goMsg, lastDecision = "Beaufsichtigte visuelle Annäherung an $targetLabel ($foundDir).") }
      if (!_state.value.liveConnected) speakReplyWithBeak(goMsg)

      // Ensure walking policy is actually enabled (`robot.enable` with `{"on": true, "toggle": false}`)!
      ensureWalkPolicyEnabled()

      // Center head (level/slightly up, never staring at the floor) and perform up to 4 supervised steps!
      curNeckPitch = -0.10f
      curHeadPitch = -0.24f
      curHeadYaw = 0f
      curHeadRoll = 0f
      sendCurrentHeadPose()
      var turnYaw = when (foundDir) {
        "links" -> 0.75
        "rechts" -> -0.75
        else -> 0.0
      }

      for (step in 1..4) {
        if (!isActive || safety.operatingLevel.level < OperatingLevel.SUPERVISED_PLAY.level) break
        val block = activeTelemetry().safetyBlockReason(System.currentTimeMillis())
        if (block != null) {
          dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true)
          val stopMsg = "Annäherung sicher gestoppt ($block)."
          _state.update { it.copy(lastReply = stopMsg, lastDecision = stopMsg) }
          return@launch
        }
        // Step 1: If target is off-center, pivot cleanly in place first (`vyaw = ±0.75 rad/s`)
        if (kotlin.math.abs(turnYaw) > 0.25) {
          executeWalkBurst(vx = 0.0, vyaw = turnYaw, durationMs = 750L, useStartKick = false)
          delay(200L)
        }
        // Step 2: Walk forward with Pollen's real 600 ms start-kick (`0.28 m/s`) + steady walk (`0.22 m/s`)!
        executeWalkBurst(vx = 0.22, vyaw = turnYaw * 0.25, durationMs = 1_300L, useStartKick = true)
        delay(320L)

        // Visual feedback check after each step
        val jpg = captureLiveFrameSuspend(if (isPersonSearch) "face" else "vision") ?: break
        if (!isPersonSearch) {
          val vRes = invokeVisionModel(
            jpg = jpg,
            systemPrompt = "Du bist eine visuelle Navigation.",
            question = "Siehst du „$targetLabel“? Antworte NUR: SIEHT: JA/NEIN | RICHTUNG: LINKS/MITTE/RECHTS | NAH: JA/NEIN",
            maxOutputTokens = 64,
          )
          val u = vRes.reply.uppercase()
          if (u.contains("NAH: JA")) {
            val doneMsg = "Da bin ich bei „$targetLabel“!"
            _state.update { it.copy(lastReply = doneMsg, lastDecision = "Ziel erreicht in $step Schritten.") }
            if (!_state.value.liveConnected) speakReplyWithBeak(doneMsg)
            return@launch
          }
          if (u.contains("SIEHT: NEIN")) break
          turnYaw = when {
            u.contains("LINKS") -> 0.65
            u.contains("RECHTS") -> -0.65
            else -> 0.0
          }
        } else {
          turnYaw = 0.0
        }
      }
      dispatchRpc("robot.move", mapOf("vx" to 0.0, "vy" to 0.0, "vyaw" to 0.0), continuousNotify = true)
      val endMsg = "Ich habe mich vorsichtig in Richtung „$targetLabel“ bewegt!"
      _state.update { it.copy(lastReply = endMsg, lastDecision = endMsg) }
      if (!_state.value.liveConnected) speakReplyWithBeak(endMsg)
    }
  }

  fun onLiveCameraFrameCaptured(jpg: ByteArray, purpose: String) {
    // If an active visual search/learning coroutine is waiting for a frame, deliver it directly!
    val waiter = pendingFrameWaiter
    if (waiter != null && !waiter.isCompleted) {
      pendingFrameWaiter = null
      waiter.complete(jpg)
      return
    }
    if (purpose == "face") {
      val cur = _state.value
      _state.update { it.copy(faceTestResult = "Prüfe Live-Kamerabild 100 % lokal (SFace-128D)…") }
      viewModelScope.launch {
        val profiles = db.loadConsentedPersonVectors()
        val res = faceRec.recognizeFromJpegBytes(
          jpegBytes = jpg,
          profiles = profiles,
          enabled = true,
          guestMode = cur.guestMode,
        )
        val greet = if (res.recognizedNames.size > 1) {
          "Hallo ${res.recognizedNames.joinToString(" und ")}! Schön euch durch meine Kamera zu sehen!"
        } else if (res.status == "recognized") {
          "Hallo ${res.personName}! Ich seh dich durch meine Enten-Kamera!"
        } else {
          res.detail
        }
        val recName = if (res.recognizedNames.isNotEmpty()) res.recognizedNames.joinToString(" & ") else ""
        _state.update {
          it.copy(
            faceTestResult = res.detail,
            recognizedPersonName = if (recName.isNotEmpty()) recName else it.recognizedPersonName,
            lastReply = greet,
            lastDecision = "Live-Kamera SFace-128D: ${res.detail}",
          )
        }
        if (recName.isNotEmpty() && liveClient.isReady()) {
          liveClient.sendTextTurn("[System-Kontext: Lokale Gesichtserkennung hat gerade $recName erkannt.]")
        } else {
          speakReplyWithBeak(greet)
        }
      }
    } else {
      val q = pendingVoiceVisionQuestion
      pendingVoiceVisionQuestion = null
      if (q != null) askGemmaVisionOnJpegBytes(jpg, q) else askGemmaVisionOnJpegBytes(jpg)
    }
  }

  fun onWebRtcPhase(phase: String, detail: String) {
    val isUp = phase == "connected"
    _state.update {
      it.copy(
        mediaConnected = isUp,
        cameraStreamStatus = detail.ifBlank { phase },
        lastDecision = if (isUp) "Live-Kamera (9443 H.264) & Steuerkanal verbunden!" else it.lastDecision,
      )
    }
  }

  fun onWebRtcControlLine(rawJson: String) {
    try {
      val obj = JSONObject(rawJson)
      if (obj.optString("method") == "robot.state") {
        val p = obj.optJSONObject("params") ?: return
        val safetyObj = p.optJSONObject("safety")
        val fallen = safetyObj?.optBoolean("fallen", false) ?: false
        val policy = p.optString("policy", "")
        val now = System.currentTimeMillis()
        policyDriving = policy.isNotEmpty() && policy != "held" && policy != "disabled"
        val posture = if (fallen) Posture.FALLEN else liveTelemetry.posture
        val followTelem = NativeFollowTelemetryParser.parse(p)
        if (followTelem != null) {
          lastNativeFollowTelemetry = followTelem
        }
        liveTelemetry = liveTelemetry.copy(
          connected = true,
          posture = posture,
          fallen = fallen,
          motorsEnabled = liveTelemetry.motorsEnabled || policyDriving,
          lastUpdatedMs = now,
          isSimulated = false,
        )
        _state.update { st ->
          val nextOverlay = if (followTelem != null && st.attentionMode != AttentionMode.LOOK_AT_ME) {
            st.trackingOverlay.copy(
              mode = st.attentionMode,
              targetLocked = followTelem.seen,
              nativeFollowTarget = followTelem.target,
              distanceM = followTelem.targetM,
              clipped = followTelem.clipped,
              personCount = followTelem.personCount,
              duckCount = followTelem.duckCount,
              isSearching = followTelem.enabled && !followTelem.seen,
              statusDe = if (followTelem.seen) {
                "Natives [follow]: Ziel „${followTelem.target}“ erfasst${followTelem.targetM?.let { d -> " (%.2f m)".format(d) } ?: ""}."
              } else {
                "Natives [follow]: suche „${followTelem.target}“ …"
              },
            )
          } else {
            st.trackingOverlay
          }
          st.copy(posture = posture, trackingOverlay = nextOverlay)
        }
      }
    } catch (_: Exception) {
    }
  }

  fun askGemmaVisionOnPhoto(uri: Uri?, question: String = "Was siehst du auf diesem Bild? Antworte kurz, freundlich und auf klarem Hochdeutsch.") {
    if (uri == null) return
    val cur = _state.value
    val (ready, readyInfo) = isVisionSlotReady(cur)
    if (!ready) {
      _state.update { it.copy(lastReply = readyInfo, lastDecision = readyInfo) }
      return
    }
    _state.update { it.copy(lastReply = "Schau mir das Foto mit $readyInfo an…") }
    viewModelScope.launch {
      val jpg = liteRt.decodeUriToJpegBytes(uri, maxDim = 512)
      if (jpg == null) {
        _state.update { it.copy(lastReply = "Foto konnte nicht im RAM dekodiert werden.") }
        return@launch
      }
      val res = invokeVisionModel(jpg, buildDuckSystemPrompt(), question) { partial ->
        _state.update { it.copy(lastReply = partial) }
      }
      _state.update {
        it.copy(
          lastReply = res.reply,
          lastDecision = res.decisionLine,
        )
      }
    }
  }

  private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

  // ── Standard Pet, Safety, Memory, Games, Cloud Keys, Sync ──────────────────

  fun runDuFlexProbe() {
    val dec = pet.evaluateDuFlexInitiative(
      nowMs = System.currentTimeMillis(),
      hour24 = 15,
      sceneNovelty = 0.85f,
      personPresent = true,
      knownName = _state.value.persons.firstOrNull()?.displayName,
      micMuted = !_state.value.micEnabled,
    )
    _state.update {
      it.copy(
        petState = pet.snapshot(),
        lastReply = dec.utterance ?: "Stille Körpersprache (${dec.gesture ?: "keine"})",
        lastDecision = "DuFlex (${dec.mode}): ${dec.factors.joinToString(" · ")}",
      )
    }
  }

  fun setOperatingLevel(level: OperatingLevel, floorAndGamepad: Boolean) {
    val effectiveConfirm = if (BuildConfig.DEFAULT_WALK_MODE) {
      floorAndGamepad || level.level >= OperatingLevel.SUPERVISED_PLAY.level
    } else {
      floorAndGamepad
    }
    val (ok, msg) = safety.setOperatingLevel(level, effectiveConfirm, effectiveConfirm)
    if (ok) {
      priorityArbiter.clearEmergencyStop()
      uiPrefs.edit().putInt("operating_level", level.level).apply()
    }
    _state.update {
      it.copy(
        operatingLevel = if (ok) level else it.operatingLevel,
        floorAndGamepadConfirmed = if (ok) effectiveConfirm else it.floorAndGamepadConfirmed,
        lastDecision = msg,
        lastReply = msg,
      )
    }
    if (ok && level.level >= OperatingLevel.SUPERVISED_PLAY.level && _state.value.liveDuckConnected) {
      viewModelScope.launch {
        ensureWalkPolicyEnabled()
        refreshRealTelemetryOnce()
      }
    }
    // When entering Level 2+ on a connected duck, lift head gently out of floor-gaze toward the user's face!
    if (ok && level.level >= OperatingLevel.SEATED_COMPANION.level && _state.value.liveDuckConnected) {
      lookAtFaceNow(steps = 2, announce = false)
    }
  }

  fun confirmAndEnableWalking() {
    val (ok, msg) = safety.setOperatingLevel(
      OperatingLevel.SUPERVISED_PLAY,
      floorConfirmed = true,
      gamepadReady = true,
    )
    if (ok) {
      priorityArbiter.clearEmergencyStop()
      uiPrefs.edit().putInt("operating_level", OperatingLevel.SUPERVISED_PLAY.level).apply()
    }
    _state.update {
      it.copy(
        operatingLevel = if (ok) OperatingLevel.SUPERVISED_PLAY else it.operatingLevel,
        floorAndGamepadConfirmed = ok,
        lastDecision = msg,
        lastReply = if (ok && it.liveDuckConnected) "LAUFEN aktiv – Motoren & Lauf-Policy werden aktiviert!" else msg,
      )
    }
    if (ok && _state.value.liveDuckConnected) {
      viewModelScope.launch {
        ensureWalkPolicyEnabled()
        refreshRealTelemetryOnce()
      }
    }
  }

  fun toggleHostHandover() {
    val take = !_state.value.hostOwnsControl
    safety.activeHostOwner = take
    safety.notifyConnectionLost()
    _state.update {
      it.copy(
        hostOwnsControl = take,
        hostStatus = if (take) "Aktiv (Smartphone)" else "Abgegeben (bereit für Windows)",
        lastDecision = if (take) "Steuerung am Smartphone übernommen, alte Befehle verworfen." else "Steuerung an Windows abgegeben.",
      )
    }
  }

  fun toggleSensor(which: String) {
    _state.update {
      when (which) {
        "mic" -> it.copy(micEnabled = !it.micEnabled)
        "camera" -> it.copy(cameraEnabled = !it.cameraEnabled)
        "speech" -> it.copy(speechEnabled = !it.speechEnabled)
        "covered" -> it.copy(cameraCovered = !it.cameraCovered)
        "personRec" -> {
          val next = !it.personRecognitionEnabled
          uiPrefs.edit().putBoolean("person_rec_enabled", next).apply()
          it.copy(personRecognitionEnabled = next)
        }
        "guest" -> it.copy(guestMode = !it.guestMode)
        "cloud" -> {
          val next = !it.allowCloud
          uiPrefs.edit().putBoolean("allow_cloud", next).apply()
          it.copy(allowCloud = next)
        }
        "dev" -> it.copy(devMode = !it.devMode)
        else -> it
      }
    }
  }

  fun selectModel(id: String) {
    _state.update { st ->
      val p = st.modelProfiles.firstOrNull { it.id == id } ?: st.activeProfile
      st.copy(selectedModelId = p.id, lastDecision = "Modell gewählt: ${p.label}")
    }
  }

  fun addCustomModel(provider: ProviderKind, modelName: String, label: String) {
    val clean = modelName.trim()
    if (clean.isEmpty()) return
    val id = "custom-${provider.code}-${SafetyParser.normalize(clean).replace(" ", "-")}"
    val profile = ModelProfile(
      id = id,
      label = label.trim().ifEmpty { "${provider.labelDe} · $clean" },
      provider = provider,
      modelName = clean,
      isCloud = provider != ProviderKind.LOCAL,
      supportsRealtimeAudio = clean.contains("live") || clean.contains("realtime"),
      notes = "Benutzerdefiniertes Modell",
      isCustom = true,
    )
    customModels.saveCustomModel(profile)
    val all = ModelCatalog.defaults + customModels.loadCustomModels()
    _state.update {
      it.copy(
        modelProfiles = all,
        selectedModelId = profile.id,
        lastDecision = "Eigenes Modell gespeichert & gewählt: ${profile.label}",
      )
    }
  }

  fun saveApiKey(provider: String, apiKey: String) {
    creds.saveApiKey(provider, apiKey)
    _state.update {
      it.copy(
        geminiKeyMasked = creds.maskedApiKey("gemini"),
        openaiKeyMasked = creds.maskedApiKey("openai"),
        apiKeysMasked = creds.allMaskedApiKeys().mapNotNull { (k, v) -> ProviderKind.fromCode(k)?.let { it to v } }.toMap(),
        lastDecision = "${provider.uppercase()} API-Key sicher im Android Keystore aktualisiert.",
      )
    }
  }

  // ── v2.0 Onboarding, LAN Discovery, Port Diagnostics & Multi-Provider Hub ──

  fun completeOnboarding() {
    uiPrefs.edit().putBoolean("onboarding_completed", true).apply()
    _state.update { it.copy(onboardingCompleted = true, lastDecision = "Schnellstart abgeschlossen.") }
  }

  fun reopenOnboarding() {
    _state.update { it.copy(onboardingCompleted = false) }
  }

  fun scanLanForDucks() {
    if (_state.value.isScanningLan) return
    _state.update {
      it.copy(
        isScanningLan = true,
        discoveredDucks = emptyList(),
        lastDecision = "Suche Microduck im WLAN (mDNS + LAN-Scan)…",
      )
    }
    viewModelScope.launch {
      val found = lanDiscovery.discoverDucks { duck ->
        _state.update { st ->
          val next = (st.discoveredDucks.filterNot { it.ip == duck.ip } + duck).sortedBy { it.ip }
          st.copy(discoveredDucks = next)
        }
      }
      _state.update {
        it.copy(
          isScanningLan = false,
          discoveredDucks = found,
          lastDecision = if (found.isEmpty()) {
            "Keine Ente automatisch gefunden – prüfe gleiches WLAN oder gib die IP manuell ein."
          } else {
            "${found.size} Ente(n) im WLAN gefunden: ${found.joinToString { d -> "${d.name} (${d.ip})" }}"
          },
        )
      }
    }
  }

  fun selectDiscoveredDuck(duck: DiscoveredDuck) {
    val chosenName = _state.value.robotName.ifBlank { duck.name }
    creds.savePairing(chosenName, duck.ip, null)
    _state.update {
      it.copy(
        robotName = creds.loadRobotName(),
        robotIp = duck.ip,
        gatewayReachable = duck.port9443Open,
        wifiLaneReachable = duck.port9444Open,
        audioBridgeReachable = duck.port9446Open,
        liveDuckStatus = "Ausgewählt: ${duck.name} (${duck.ip}) · ${if (it.hasSetupCode) "bereit zum Verbinden" else "Setup-QR fehlt noch"}",
        lastDecision = "Ente aus WLAN-Suche übernommen: ${duck.name} (${duck.ip})",
      )
    }
  }

  fun onQrSetupCodeScanned(parsed: ParsedSetupCode) {
    val name = _state.value.robotName.ifBlank { parsed.robotId }
    val ip = _state.value.robotIp.trim()
    creds.savePairing(name, ip, parsed.canonicalCode)
    _state.update {
      it.copy(
        robotName = creds.loadRobotName(),
        hasSetupCode = true,
        setupCodeRobotId = parsed.robotId,
        liveDuckStatus = if (ip.isNotBlank()) {
          "QR-Code (${parsed.robotId}) gesichert – verbinde mit $ip…"
        } else {
          "QR-Code (${parsed.robotId}) sicher im Keystore gespeichert! Suche jetzt noch deine Ente im WLAN."
        },
        lastDecision = "Setup-QR offline gescannt & im Keystore gespeichert (ID: ${parsed.robotId}).",
      )
    }
    if (ip.isNotBlank()) {
      connectToRealDuck()
    }
  }

  fun runPortDiagnostics() {
    val cur = _state.value
    viewModelScope.launch {
      val report = lanDiscovery.runPortDiagnostics(
        ip = cur.robotIp,
        hasSetupCode = cur.hasSetupCode,
        lastError = cur.liveDuckStatus,
      )
      _state.update {
        it.copy(
          portDiagnostics = report,
          gatewayReachable = report.port9443,
          wifiLaneReachable = report.port9444,
          audioBridgeReachable = report.port9446,
          lastDecision = "Diagnose (${report.ip.ifEmpty { "keine IP" }}): ${report.hintDe}",
        )
      }
    }
  }

  fun onAudioBridgeStatusChanged(running: Boolean) {
    if (running) {
      uiPrefs.edit().putBoolean("use_duck_speaker", true).apply()
      _state.update {
        it.copy(
          audioBridgeReachable = true,
          useDuckSpeaker = true,
          lastDecision = "Enten-Audio-Brücke (9446) aktiv – verbinde Enten-Lautsprecher …",
        )
      }
      viewModelScope.launch {
        val ok = ensureDuckAudioConnected(allowStandalone = true)
        if (ok) {
          _state.update {
            it.copy(lastDecision = "Enten-Audio-Brücke (9446) verbunden & Enten-Lautsprecher aktiviert!")
          }
        }
      }
    } else {
      if (duckAudio.isConnected) {
        duckAudio.disconnect()
      }
      _state.update {
        it.copy(
          audioBridgeReachable = false,
          duckAudioConnected = false,
          lastDecision = "Enten-Audio-Brücke (9446) entfernt.",
        )
      }
    }
  }

  fun saveProviderConfig(config: ProviderConfig) {
    providerPrefs.saveProviderConfig(config)
    _state.update {
      it.copy(
        providerConfigs = it.providerConfigs + (config.provider to config),
        lastDecision = "Anbieter-Konfiguration gespeichert: ${config.provider.labelDe} (${config.normalizedBaseUrl()})",
      )
    }
  }

  fun saveProviderApiKey(provider: ProviderKind, apiKey: String) {
    saveApiKey(provider.code, apiKey)
  }

  fun testProviderAndFetchModels(provider: ProviderKind) {
    if (_state.value.testingProvider == provider) return
    val cur = _state.value
    val cfg = cur.providerConfigs[provider] ?: ProviderConfig(provider = provider)
    val apiKey = creds.loadApiKey(provider.code)
    _state.update {
      it.copy(
        testingProvider = provider,
        lastDecision = "Prüfe Verbindung & lade Modelle für ${provider.labelDe}…",
      )
    }
    viewModelScope.launch {
      val res = ProviderRegistryClient.testConnectionAndFetchModels(
        config = cfg,
        apiKey = apiKey,
        allowCloud = _state.value.allowCloud,
        cachedLocalModels = _state.value.cachedLiteRtModels,
      )
      val updatedCfg = cfg.copy(
        localFlavor = res.detectedFlavor ?: cfg.localFlavor,
        lastTestedAtMs = System.currentTimeMillis(),
        lastTestOk = res.ok,
        lastTestMessage = res.messageDe,
      )
      providerPrefs.saveProviderConfig(updatedCfg)
      if (res.ok) {
        providerPrefs.saveCachedModelsForProvider(provider, res.models)
      }
      _state.update { st ->
        st.copy(
          testingProvider = null,
          providerConfigs = st.providerConfigs + (provider to updatedCfg),
          connectionResults = st.connectionResults + (provider to res),
          discoveredModels = if (res.ok) st.discoveredModels + (provider to res.models) else st.discoveredModels,
          lastDecision = "${provider.labelDe}: ${res.messageDe}",
        )
      }
    }
  }

  fun selectVoiceChatModel(ref: ModelSelectionRef, isRealtime: Boolean) {
    val cur = _state.value
    val nextRouting = if (isRealtime) {
      cur.routing.copy(
        voiceLiveModel = ref,
        useRealtimeVoiceWhenAvailable = true,
      )
    } else {
      cur.routing.copy(
        chatModel = ref,
        useRealtimeVoiceWhenAvailable = false,
      )
    }
    providerPrefs.saveRoutingConfig(nextRouting)
    val nextLiveProvider = when {
      isRealtime && ref.provider == ProviderKind.GEMINI -> LiveProvider.GEMINI_LIVE
      isRealtime && ref.provider == ProviderKind.OPENAI -> LiveProvider.OPENAI_REALTIME
      else -> cur.liveProvider
    }
    val cloudNote = if (ref.isCloud && !cur.allowCloud) " (Hinweis: Cloud-Schalter noch aus)" else ""
    _state.update {
      it.copy(
        routing = nextRouting,
        liveProvider = nextLiveProvider,
        lastDecision = "Sprach-/Chat-Slot: ${ref.displayName} (${ref.provider.code})$cloudNote",
      )
    }
  }

  fun selectVisionModel(ref: ModelSelectionRef) {
    val nextRouting = _state.value.routing.copy(visionModel = ref)
    providerPrefs.saveRoutingConfig(nextRouting)
    val cloudNote = if (ref.isCloud && !_state.value.allowCloud) " (Hinweis: Cloud-Schalter noch aus)" else ""
    _state.update {
      it.copy(
        routing = nextRouting,
        lastDecision = "Vision-/Kamera-Slot: ${ref.displayName} (${ref.provider.code})$cloudNote",
      )
    }
  }

  fun setLiveVisionBridgeMode(mode: LiveVisionBridgeMode) {
    val nextRouting = _state.value.routing.copy(liveVisionBridge = mode)
    providerPrefs.saveRoutingConfig(nextRouting)
    _state.update {
      it.copy(
        routing = nextRouting,
        lastDecision = "Live-Kamera-Brücke: ${mode.labelDe}",
      )
    }
  }

  fun proposeRoutine(phrase: String, actionsCsv: String) {
    val acts = actionsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    val (ok, msg) = SafetyParser.validateCustomRoutine(phrase, acts)
    if (!ok) {
      _state.update { it.copy(lastReply = msg, lastDecision = "Lernregel abgewiesen: $msg") }
      return
    }
    val id = "routine-${SafetyParser.normalize(phrase).replace(" ", "-")}"
    pendingRoutine = Triple(id, phrase.trim(), acts)
    _state.update {
      it.copy(
        pendingRoutineText = "Vorschau „${phrase.trim()}“ → ${acts.joinToString(", ")} (mit „Genau so“ speichern)",
        lastDecision = "Lernvorschau bereit für „${phrase.trim()}“.",
      )
    }
  }

  fun deleteRoutine(id: String) {
    db.deleteRoutine(id)
    _state.update { it.copy(routines = db.listRoutines(), lastDecision = "Routine gelöscht (Tombstone gesetzt).") }
  }

  fun learnObject(label: String) {
    val clean = label.trim().ifEmpty { "Mein Lieblingshäferl" }
    val id = "obj-${SafetyParser.normalize(clean).replace(" ", "-")}"
    db.upsertObject(id, clean, "tasse", listOf(listOf(0.15, 0.35, 0.85), listOf(0.18, 0.32, 0.82)))
    _state.update { it.copy(objects = db.listObjects(), lastDecision = "Gegenstand „$clean“ mit Merkmalsvektoren gemerkt.") }
  }

  fun deleteObject(id: String) {
    db.deleteObject(id)
    _state.update { it.copy(objects = db.listObjects(), lastDecision = "Gegenstand vergessen.") }
  }

  fun deletePerson(id: String) {
    db.deletePerson(id)
    _state.update { it.copy(persons = db.listPersons(), lastDecision = "Personenprofil gelöscht.") }
  }

  fun runGameAction(action: String) {
    val msg = when (action) {
      "missing_start" -> games.startWhatsMissing(listOf("Häferl", "Schlüssel", "Stift"))
      "missing_eval" -> games.evaluateWhatsMissing(listOf("Häferl", "Stift"))
      "mug_start" -> games.startFindMug("Lieblingshäferl", "links")
      "mug_ok" -> games.feedbackFindMug(true)
      "copy_start" -> games.startCopyMe()
      "copy_ok" -> games.submitCopyMe(true)
      else -> ""
    }
    _state.update { it.copy(gameOutput = msg, lastDecision = "Spiel: $msg") }
  }

  fun runOfflineTtsProbe() {
    viewModelScope.launch {
      _state.update { it.copy(ttsProbeStatus = "Prüfe deutsche Offline-Stimme im RAM…") }
      val (_, res) = tts.synthesizeOfflineWav("Siebenundvierzig. Das Häferl ist blau.")
      _state.update {
        it.copy(
          ttsProbeStatus = res.detail,
          lastDecision = "Smartphone Offline-TTS: ${res.detail}",
        )
      }
    }
  }

  fun saveRobotPairing(name: String, ip: String, setupCode: String) {
    val cleanCode = setupCode.trim()
    if (cleanCode.isNotEmpty()) {
      val parsed = PollenSetupCodeParser.parse(cleanCode)
      if (parsed == null) {
        _state.update {
          it.copy(
            liveDuckStatus = "Setup-Code-Format ungültig. Erwartet: md1:<erstname>:<64hex> (vom QR-Sticker).",
            lastDecision = "Setup-Code-Format abgelehnt (nicht md1:<id>:<64hex>).",
          )
        }
        return
      }
      creds.savePairing(name.trim(), ip.trim(), parsed.canonicalCode)
    } else {
      creds.savePairing(name.trim(), ip.trim(), null)
    }
    val saved = PollenSetupCodeParser.parse(creds.loadSetupCode())
    val savedIp = creds.loadRobotIp()
    _state.update {
      it.copy(
        robotName = creds.loadRobotName(),
        robotIp = savedIp,
        hasSetupCode = creds.hasSetupCode(),
        setupCodeRobotId = saved?.robotId ?: "",
        liveDuckStatus = when {
          saved != null && savedIp.isNotBlank() -> "Bereit zum Verbinden mit $savedIp (ID: ${saved.robotId})"
          saved != null -> "Setup-Code (ID: ${saved.robotId}) gespeichert – WLAN-IP fehlt noch."
          else -> "Kopplungsdaten gespeichert – Setup-Code md1:... fehlt noch."
        },
        lastDecision = "Kopplungsdaten im Android Keystore gespeichert (kein Backup, kein Export).",
      )
    }
  }

  fun connectToRealDuck() {
    v4Coordinator.cancelAutoReconnect()
    v4Coordinator.notifyConnecting()
    viewModelScope.launch {
      connectToRealDuckSuspend(fromAutoReconnect = false)
    }
  }

  private suspend fun connectToRealDuckSuspend(fromAutoReconnect: Boolean = false): Result<Unit> {
    val ip = _state.value.robotIp.trim()
    if (ip.isEmpty()) {
      val msg = "WLAN-IP fehlt! Bitte in ⚙ Werkstatt → Ente verbinden eintragen."
      _state.update {
        it.copy(
          liveDuckStatus = msg,
          lastReply = "Bitte trage zuerst die WLAN-IP deiner Microduck unter ⚙ Werkstatt → Ente verbinden ein.",
          lastDecision = "Verbindung gestoppt: keine WLAN-IP gespeichert.",
        )
      }
      return Result.failure(IllegalStateException(msg))
    }
    val rawCode = creds.loadSetupCode()
    val parsed = PollenSetupCodeParser.parse(rawCode)
    if (parsed == null) {
      val msg = "Setup-Code (md1:...) fehlt! Bitte in ⚙ Werkstatt → Ente koppeln einfügen."
      _state.update {
        it.copy(
          liveDuckStatus = msg,
          lastReply = "Bitte füge zuerst den QR-Setup-Code (md1:...) deiner Microduck unter ⚙ Werkstatt → Ente koppeln ein.",
          lastDecision = "Verbindung gestoppt: kein gültiger md1:-Setup-Code im Keystore.",
        )
      }
      return Result.failure(IllegalStateException(msg))
    }
    cancelAllActiveMotionJobs()
    telemetryJob?.cancel()
    mediaProxy.close()
    _state.update {
      it.copy(
        liveDuckStatus = if (fromAutoReconnect) {
          "Verbinde automatisch neu mit $ip (ID: ${parsed.robotId})…"
        } else {
          "Authentifiziere Noise NNpsk0 mit $ip (ID: ${parsed.robotId})…"
        },
        cameraStreamStatus = "Authentifiziere Live-Kamera-Tunnel (9443)…",
      )
    }
    val laneRes = wifiLane.connect(ip, parsed)
    if (laneRes.isFailure) {
      val rawErr = laneRes.exceptionOrNull()?.message ?: "Verbindung fehlgeschlagen"
      val friendly = when {
        rawErr.contains("EACCES") || rawErr.contains("Permission") ->
          "Android blockiert lokales Netzwerk. Bitte unter Einstellungen → Apps → Microduck KI → Berechtigungen → Geräte in der Nähe erlauben!"
        rawErr.contains("tag") || rawErr.contains("ungültig") || rawErr.contains("EOF") ->
          "Authentifizierung von $ip abgelehnt – stimmt der QR-Setup-Code (md1:${parsed.robotId}:…)?"
        else -> "Konnte $ip:9444 nicht erreichen: $rawErr (Gleiches WLAN wie die Ente?)"
      }
      _state.update {
        it.copy(
          simulated = true,
          liveDuckConnected = false,
          liveDuckStatus = friendly,
          lastDecision = friendly,
          lastReply = friendly,
        )
      }
      return Result.failure(IllegalStateException(friendly))
    }

    // Authenticated! Read real identity, volume, health & posture immediately
    val infoRes = wifiLane.call("system.info")
    val info = infoRes.getOrNull()
    val realName = info?.optString("name")?.ifBlank { _state.value.robotName } ?: _state.value.robotName
    val realSerial = info?.optString("serial") ?: ""
    creds.savePairing(realName, ip, null)
    val volRes = wifiLane.call("robot.volume").getOrNull()
    val realVol = if (volRes != null && volRes.has("volume")) volRes.optInt("volume", _state.value.duckVolumePct).coerceIn(0, 100) else _state.value.duckVolumePct
    duckAudio.volumeScale = (realVol / 100f).coerceIn(0f, 1.25f)

    refreshRealTelemetryOnce()

    // Also open the authenticated local loopback media tunnel (9443) AND optional duck-audio-bridge (9446)!
    val mediaRes = mediaProxy.open(ip, parsed)
    val wsUrl = mediaRes.getOrNull()?.wsUrl
    val audioRes = duckAudio.connect(ip, parsed)
    val duckAudioUp = audioRes.isSuccess

    val duckId = parsed.robotId.ifBlank { realSerial.ifBlank { "default" } }
    duckRegistry.saveProfile(
      SavedDuckProfile(
        id = duckId,
        name = realName.ifBlank { "Microduck" },
        serial = realSerial,
        ip = ip,
        robotId = parsed.robotId,
        lastConnectedMs = System.currentTimeMillis(),
      )
    )
    duckRegistry.setActiveDuckId(duckId)
    val caps = capabilityDiscovery.discover(wifiRpcAdapter)
    val liveBindings = controllerConfig.readBindings(
      wifiRpcAdapter,
      availableSkills = (caps.builtInSkills + caps.installedSkills).toSet(),
    ).getOrNull()

    v4Coordinator.notifyConnected()

    _state.update {
      it.copy(
        simulated = false,
        liveDuckConnected = true,
        robotName = realName,
        robotSerial = realSerial,
        duckVolumePct = realVol,
        activeDuckId = duckId,
        savedDucks = duckRegistry.listProfiles(),
        capabilities = caps,
        robotSettings = settingsRepo.getEntries(duckId),
        installedSkills = skillRegistry.listInstalled(duckId),
        favoriteSkills = skillRegistry.getFavorites(duckId),
        customSequences = sequenceStore.listSequences(duckId),
        controllerProfiles = controllerConfig.listProfiles(duckId),
        padBindings = liveBindings ?: it.padBindings,
        gatewayReachable = mediaRes.isSuccess,
        wifiLaneReachable = true,
        audioBridgeReachable = duckAudioUp,
        duckAudioConnected = duckAudioUp,
        mediaWsUrl = wsUrl,
        cameraStreamStatus = if (wsUrl != null) {
          "Noise-Tunnel zu $realName (9443) steht – starte H.264 Kamera…"
        } else {
          "WLAN-Steuerung verbunden, Kamera-Tunnel (9443) nicht verfügbar: ${mediaRes.exceptionOrNull()?.message}"
        },
        liveDuckStatus = if (duckAudioUp) {
          "LIVE verbunden mit $realName ($ip) · Kamera + Steuerung + Enten-Mikro/Lautsprecher (9446)!"
        } else {
          "LIVE verbunden mit $realName ($ip) · Noise NNpsk0 OK (Audio-Bridge 9446 noch aus)"
        },
        lastReply = "Hallo! Ich bin ${realName.ifBlank { "Microduck" }} – echt verbunden über WLAN! (Stufe ${safety.operatingLevel.level})",
        lastDecision = "Echte Microduck verbunden: $realName ($ip, Serial: ${realSerial.ifEmpty { "k.A." }}, Audio9446=$duckAudioUp)",
      )
    }

    // Background 3-second heartbeat keeps SafetyGatekeeper fresh, renews btd::lane 60s lease,
    // and auto-recovers Port 9446 audio bridge if it dropped while Port 9444 stayed up!
    telemetryJob = viewModelScope.launch {
      var tick = 0
      while (isActive && wifiLane.isConnected) {
        delay(3_000L)
        tick++
        val ok = refreshRealTelemetryOnce()
        if (!ok && !wifiLane.isConnected) {
          disconnectFromRealDuck("Verbindung zu $realName unterbrochen.", unexpected = true)
          break
        }
        val cur = _state.value
        if (tick % 5 == 0 && !duckAudio.isConnected && (cur.useDuckSpeaker || cur.useDuckMic)) {
          val reconnected = duckAudio.connect(ip, parsed, timeoutMs = 1_200).isSuccess
          if (reconnected) {
            _state.update {
              it.copy(duckAudioConnected = true, audioBridgeReachable = true)
            }
          }
        }
      }
    }
    return Result.success(Unit)
  }

  private suspend fun refreshRealTelemetryOnce(): Boolean {
    val health = wifiLane.call("robot.health").getOrNull() ?: return false
    val policies = wifiLane.call("robot.policies").getOrNull()
    val batObj = health.optJSONObject("battery")
    val pct = if (batObj != null && batObj.has("percent")) batObj.optDouble("percent", 86.0).toInt().coerceIn(0, 100) else _state.value.batteryPct
    val motorsObj = health.optJSONObject("motors")
    val maxTemp = if (motorsObj != null && motorsObj.has("max_c")) motorsObj.optDouble("max_c").toFloat() else _state.value.motorTempC
    val healthy = health.optBoolean("healthy", true)
    val enabled = policies?.optBoolean("enabled", false) ?: false
    policyDriving = enabled
    val sitting = if (policies != null && policies.has("sitting") && !policies.isNull("sitting")) policies.optBoolean("sitting") else null
    val fallen = liveTelemetry.fallen
    val posture = when {
      fallen -> Posture.FALLEN
      sitting == true -> Posture.SITTING
      sitting == false -> Posture.STANDING
      else -> if (liveTelemetry.posture != Posture.UNKNOWN && liveTelemetry.posture != Posture.FALLEN) liveTelemetry.posture else Posture.SITTING
    }
    liveTelemetry = RobotTelemetry(
      connected = true,
      posture = posture,
      motorsEnabled = healthy && (enabled || sitting != null),
      batteryPct = pct,
      motorTempC = maxTemp,
      pickedUp = false,
      fallen = fallen,
      busyAction = null,
      lastUpdatedMs = System.currentTimeMillis(),
      isSimulated = false,
    )
    _state.update {
      it.copy(
        batteryPct = pct,
        motorTempC = maxTemp,
        posture = posture,
      )
    }
    return true
  }

  fun reopenLiveMediaStream() {
    if (!_state.value.liveDuckConnected) {
      connectToRealDuck()
      return
    }
    val ip = _state.value.robotIp.trim()
    if (ip.isEmpty()) return
    val parsed = PollenSetupCodeParser.parse(creds.loadSetupCode()) ?: return
    viewModelScope.launch {
      mediaProxy.close()
      _state.update { it.copy(mediaWsUrl = null, mediaConnected = false, cameraStreamStatus = "Starte Live-Kamera neu…") }
      val res = mediaProxy.open(ip, parsed)
      val wsUrl = res.getOrNull()?.wsUrl
      _state.update {
        it.copy(
          mediaWsUrl = wsUrl,
          cameraStreamStatus = if (wsUrl != null) "Verbinde mit H.264 Kamera…" else "Kamera-Tunnel fehlgeschlagen: ${res.exceptionOrNull()?.message}",
        )
      }
    }
  }

  @JvmOverloads
  fun disconnectFromRealDuck(
    reason: String = "Getrennt (Simulation wieder aktiv).",
    unexpected: Boolean = false,
  ) {
    cancelAllActiveMotionJobs()
    telemetryJob?.cancel()
    telemetryJob = null
    duckAudio.disconnect()
    mediaProxy.close()
    wifiLane.disconnect()
    safety.notifyConnectionLost()
    liveTelemetry = RobotTelemetry(isSimulated = false)
    _state.update {
      it.copy(
        simulated = true,
        liveDuckConnected = false,
        duckAudioConnected = false,
        duckMicLevel = 0f,
        mediaWsUrl = null,
        mediaConnected = false,
        liveDuckStatus = reason,
        cameraStreamStatus = "Nicht verbunden · Tippe auf „MIT ENTE VERBINDEN“ oder nutze Offline-Foto-Vision.",
        lastDecision = reason,
      )
    }
    val shouldAutoReconnect = unexpected &&
      v4Coordinator.connectionSupervisor.currentState().autoReconnectEnabled &&
      _state.value.robotIp.isNotBlank() &&
      creds.hasSetupCode()
    if (shouldAutoReconnect) {
      v4Coordinator.connectionSupervisor.startAutoReconnect(
        scope = viewModelScope,
        connectAttempt = { connectToRealDuckSuspend(fromAutoReconnect = true) },
        initialErrorDe = reason,
      )
    } else {
      v4Coordinator.cancelAutoReconnect()
    }
  }

  fun probeRobotLan() {
    val ip = _state.value.robotIp.trim()
    if (ip.isEmpty()) {
      _state.update { it.copy(lastDecision = "Bitte zuerst eine WLAN-IP eintragen.") }
      return
    }
    viewModelScope.launch {
      val gw = DuckLanAudioClient.probeTcpReachable(ip, PollenProtocol.GATEWAY_PORT)
      val lane = DuckLanAudioClient.probeTcpReachable(ip, PollenProtocol.WIFI_RPC_LANE_PORT)
      val ab = DuckLanAudioClient.probeTcpReachable(ip, PollenProtocol.AUDIO_BRIDGE_PORT)
      _state.update {
        it.copy(
          gatewayReachable = gw,
          wifiLaneReachable = lane,
          audioBridgeReachable = ab,
          lastDecision = "LAN-Prüfung $ip: Media(9443)=$gw · Wi-Fi-Lane(9444)=$lane · Audio-Bridge(9446)=$ab",
        )
      }
    }
  }

  fun exportSync(passphrase: String): String {
    return try {
      val env = db.exportEncrypted(passphrase)
      _state.update { it.copy(syncOutput = "Verschlüsselter Export erstellt (${env.length} Zeichen, ohne API-/Roboterschlüssel & Biometrie).") }
      env
    } catch (ex: Exception) {
      _state.update { it.copy(syncOutput = "Export-Fehler: ${ex.message}") }
      ""
    }
  }

  fun importSync(envelope: String, passphrase: String) {
    try {
      val msg = db.applyEncryptedImport(envelope, passphrase)
      _state.update {
        it.copy(
          routines = db.listRoutines(),
          objects = db.listObjects(),
          syncOutput = msg,
          lastDecision = msg,
        )
      }
    } catch (ex: Exception) {
      _state.update { it.copy(syncOutput = "Import-Fehler: ${ex.message}") }
    }
  }

  fun markOfflineCard(key: String, status: String) {
    _state.update { it.copy(offlineCardNotes = it.offlineCardNotes + (key to status)) }
  }

  // ══════════════════════════════════════════════════════════════════════════
  // v3.0 Modular Platform Actions: Multi-Duck, Settings, Attention, Skill Hub,
  // Dynamic Skill Control, Visual Sequence Runner & Controller Configurator
  // ══════════════════════════════════════════════════════════════════════════

  private fun currentDuckId(): String = _state.value.activeDuckId.ifBlank { "default" }

  fun toggleExpertSettingsMode() {
    _state.update { it.copy(expertSettingsMode = !it.expertSettingsMode) }
  }

  fun refreshCapabilitiesAndSkills() {
    viewModelScope.launch {
      val duckId = currentDuckId()
      val caps = if (_state.value.liveDuckConnected) {
        capabilityDiscovery.discover(wifiRpcAdapter)
      } else {
        capabilityDiscovery.simulatedSnapshot(
          installedSkills = skillRegistry.listInstalled(duckId).map { it.name },
        )
      }
      val allSkills = (caps.builtInSkills + caps.installedSkills).toSet()
      val bindings = if (_state.value.liveDuckConnected) {
        controllerConfig.readBindings(wifiRpcAdapter, allSkills).getOrNull()
      } else {
        null
      }
      _state.update {
        it.copy(
          capabilities = caps,
          padBindings = bindings ?: it.padBindings,
          robotSettings = settingsRepo.getEntries(duckId),
          lastDecision = "Fähigkeiten aktualisiert (Firmware: ${caps.firmwareVersion}, API ${caps.modelApi}).",
        )
      }
    }
  }

  fun applyRobotSetting(key: String, value: String, safetyConfirmed: Boolean = false) {
    viewModelScope.launch {
      val duckId = currentDuckId()
      val entry = settingsRepo.applySetting(
        duckId = duckId,
        key = key,
        value = value,
        rpc = if (_state.value.liveDuckConnected) wifiRpcAdapter else null,
        safetyConfirmed = safetyConfirmed,
      )
      // Keep matching app-local controls synced immediately
      when (key) {
        "app.face_gaze_smoothing" -> {
          val v = value.toFloatOrNull()
          if (v != null) updateFaceGazeConfig(_state.value.faceGazeConfig.copy(smoothingAlpha = v))
        }
        "app.face_gaze_deadzone" -> {
          val v = value.toFloatOrNull()
          if (v != null) updateFaceGazeConfig(_state.value.faceGazeConfig.copy(deadzone = (v / 100f).coerceIn(0.02f, 0.25f)))
        }
        "app.face_gaze_max_speed" -> {
          val v = value.toFloatOrNull()
          if (v != null) updateFaceGazeConfig(_state.value.faceGazeConfig.copy(maxAngularVelRadS = v))
        }
        "robot.volume" -> {
          value.toIntOrNull()?.let { vol ->
            duckAudio.volumeScale = (vol / 100f).coerceIn(0f, 1.25f)
            uiPrefs.edit().putInt("duck_volume_pct", vol.coerceIn(0, 100)).apply()
            _state.update { it.copy(duckVolumePct = vol.coerceIn(0, 100)) }
          }
        }
      }
      _state.update {
        it.copy(
          robotSettings = settingsRepo.getEntries(duckId),
          lastDecision = "${entry.def.labelDe}: ${entry.value} (${entry.saveState.name})${entry.errorMessageDe?.let { e -> " – $e" } ?: ""}",
        )
      }
    }
  }

  fun resetRobotSetting(key: String) {
    val duckId = currentDuckId()
    val entry = settingsRepo.resetSetting(duckId, key)
    _state.update {
      it.copy(
        robotSettings = settingsRepo.getEntries(duckId),
        lastDecision = "Einstellung „${entry?.def?.labelDe ?: key}“ auf Standard zurückgesetzt.",
      )
    }
  }

  fun buildRobotctlCommand(key: String, value: String): String =
    runCatching { settingsRepo.buildRobotctlCommand(key, value) }
      .getOrElse { "# Ungültiger Parameter" }

  fun switchSavedDuck(duckId: String) {
    val profile = duckRegistry.getProfile(duckId) ?: return
    cancelAllActiveMotionJobs()
    duckRegistry.setActiveDuckId(duckId)
    val caps = capabilityDiscovery.simulatedSnapshot(
      installedSkills = skillRegistry.listInstalled(duckId).map { it.name },
    )
    _state.update {
      it.copy(
        activeDuckId = duckId,
        robotName = profile.name,
        robotIp = profile.ip,
        robotSerial = profile.serial,
        savedDucks = duckRegistry.listProfiles(),
        capabilities = if (it.liveDuckConnected) it.capabilities else caps,
        robotSettings = settingsRepo.getEntries(duckId),
        installedSkills = skillRegistry.listInstalled(duckId),
        favoriteSkills = skillRegistry.getFavorites(duckId),
        customSequences = sequenceStore.listSequences(duckId),
        controllerProfiles = controllerConfig.listProfiles(duckId),
        lastDecision = "Aktive Ente gewechselt zu „${profile.name}“ ($duckId) – Einstellungen & Skills getrennt geladen.",
      )
    }
  }

  fun deleteSavedDuck(duckId: String) {
    duckRegistry.removeProfile(duckId)
    val remaining = duckRegistry.listProfiles()
    val nextId = duckRegistry.getActiveDuckId() ?: remaining.firstOrNull()?.id ?: "default"
    _state.update {
      it.copy(
        savedDucks = remaining,
        activeDuckId = nextId,
        robotSettings = settingsRepo.getEntries(nextId),
        installedSkills = skillRegistry.listInstalled(nextId),
        favoriteSkills = skillRegistry.getFavorites(nextId),
        customSequences = sequenceStore.listSequences(nextId),
        controllerProfiles = controllerConfig.listProfiles(nextId),
        lastDecision = "Gespeicherte Ente „$duckId“ entfernt.",
      )
    }
  }

  // ── Feature 3: Attention & Biometric-Free Smooth Face Gaze ───────────────

  fun setAttentionMode(mode: AttentionMode, walkConfirmed: Boolean = false) {
    if (mode.requiresWalkConfirm && !walkConfirmed) {
      val msg = "„Folge mir“ erfordert eine ausdrückliche Sicherheitsbestätigung für freies Laufen!"
      _state.update { it.copy(lastDecision = msg, lastReply = msg) }
      return
    }
    attentionTrackingJob?.cancel()
    attentionTrackingJob = null
    if (mode == AttentionMode.OFF) {
      faceGazeController.reset()
      _state.update {
        it.copy(
          attentionMode = AttentionMode.OFF,
          trackingOverlay = TrackingOverlayState(mode = AttentionMode.OFF, statusDe = "Aufmerksamkeit aus."),
          lastDecision = "Aufmerksamkeit deaktiviert.",
        )
      }
      return
    }

    priorityArbiter.clearEmergencyStop()

    if (mode.usesLocalFaceGaze) {
      // Biometric-free local geometric face gaze tracking (NEVER loads SFace vectors or identity!)
      if (safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) {
        safety.setOperatingLevel(OperatingLevel.SEATED_COMPANION, floorConfirmed = false, gamepadReady = false)
      }
      faceGazeController.updateConfig(_state.value.faceGazeConfig)
      _state.update {
        it.copy(
          attentionMode = mode,
          trackingOverlay = TrackingOverlayState(
            mode = mode,
            statusDe = "Schau mich an aktiv – suche Gesicht (rein geometrisch, ohne Biometrie) …",
            isSearching = true,
          ),
          lastDecision = "Blickkontakt-Modus „Schau mich an“ gestartet (lokal, ohne Laufen).",
        )
      }
      attentionTrackingJob = viewModelScope.launch {
        var lastTickMs = System.currentTimeMillis()
        while (isActive && _state.value.attentionMode == AttentionMode.LOOK_AT_ME) {
          val now = System.currentTimeMillis()
          val dt = ((now - lastTickMs).coerceAtLeast(50L) / 1000f).coerceIn(0.05f, 0.25f)
          lastTickMs = now

          val faces = if (_state.value.mediaConnected) {
            val jpg = captureLiveFrameSuspend("gaze", timeoutMs = 600L)
            if (jpg != null) {
              listOfNotNull(faceRec.detectLargestFaceBox(jpg))
            } else {
              emptyList()
            }
          } else {
            emptyList()
          }

          val step = faceGazeController.update(faces = faces, dtSeconds = dt, nowMs = now)
          if (step.shouldSendCommand) {
            curNeckPitch = step.pose.neckPitch
            curHeadPitch = step.pose.headPitch
            curHeadYaw = step.pose.headYaw
            curHeadRoll = step.pose.headRoll
            sendCurrentHeadPose()
          }
          val overlay = faceGazeController.buildOverlayState(
            mode = AttentionMode.LOOK_AT_ME,
            faces = faces,
            step = step,
            nativeTelemetry = null,
          )
          _state.update { it.copy(trackingOverlay = overlay) }
          delay(150L)
        }
      }
    } else {
      // Native firmware [follow] mode (observing people/ducks or walk-confirmed FOLLOW_ME)
      val walkFlag = mode == AttentionMode.FOLLOW_ME && walkConfirmed
      val target = mode.nativeFollowTarget ?: "person"
      val duckId = currentDuckId()
      viewModelScope.launch {
        settingsRepo.setLocalValue(duckId, "follow.enabled", "true")
        settingsRepo.setLocalValue(duckId, "follow.target", target)
        settingsRepo.setLocalValue(duckId, "follow.head", "true")
        settingsRepo.setLocalValue(duckId, "follow.walk", walkFlag.toString(), safetyConfirmed = walkConfirmed)
        val statusMsg = if (walkFlag) {
          "Folge-mir-Modus aktiv (Laufen bestätigt · Ziel: $target). STOPP bricht sofort ab."
        } else {
          "Modus „${mode.labelDe}“ aktiv (Kopfverfolgung, Laufen AUS · Ziel: $target)."
        }
        _state.update {
          it.copy(
            attentionMode = mode,
            robotSettings = settingsRepo.getEntries(duckId),
            trackingOverlay = TrackingOverlayState(
              mode = mode,
              nativeFollowTarget = target,
              isSearching = true,
              statusDe = statusMsg,
            ),
            lastDecision = statusMsg,
          )
        }
      }
    }
  }

  fun updateFaceGazeConfig(newConfig: FaceGazeConfig) {
    faceGazeController.updateConfig(newConfig)
    _state.update {
      it.copy(
        faceGazeConfig = newConfig,
        lastDecision = "Blickführung angepasst (Glättung=%.2f, Totzone=%.0f%%, Tempo=%.2f rad/s)."
          .format(newConfig.smoothingAlpha, newConfig.deadzone * 100f, newConfig.maxAngularVelRadS),
      )
    }
  }

  fun resetFaceGazeNeutral() {
    faceGazeController.reset()
    val cfg = _state.value.faceGazeConfig
    curNeckPitch = cfg.neutralNeckPitch
    curHeadPitch = cfg.neutralPitch
    curHeadYaw = cfg.neutralYaw
    curHeadRoll = cfg.neutralRoll
    sendCurrentHeadPose()
    _state.update {
      it.copy(
        trackingOverlay = it.trackingOverlay.copy(statusDe = "Kopf sanft in Neutralposition zentriert."),
        lastDecision = "Blickführung auf Neutralposition zurückgesetzt.",
      )
    }
  }

  // ── Feature 4 & 5: Skill Hub Catalog, Safe Install, Dynamic Control ──────

  fun refreshSkillCatalog(query: String = "") {
    viewModelScope.launch {
      _state.update { it.copy(catalogLoading = true, catalogError = null) }
      val duckId = currentDuckId()
      val installedRepos = skillRegistry.listInstalled(duckId).mapNotNull { it.repoId }.toSet()
      val favs = skillRegistry.getFavorites(duckId)
      val res = hfSkillCatalog.fetchCatalog(
        robotModelApi = _state.value.capabilities.modelApi.coerceAtLeast(1),
        communityAllowed = _state.value.communitySkillsOptIn,
        installedRepoIds = installedRepos,
        favoriteRepoIds = favs,
      )
      res.fold(
        onSuccess = { items ->
          _state.update {
            it.copy(
              catalogItems = items,
              catalogLoading = false,
              catalogError = null,
              lastDecision = "Hugging-Face-Katalog geladen: ${items.size} echte Microduck-Skills.",
            )
          }
        },
        onFailure = { ex ->
          val cached = hfSkillCatalog.loadCachedCatalog()
          _state.update {
            it.copy(
              catalogItems = if (it.catalogItems.isNotEmpty()) it.catalogItems else cached,
              catalogLoading = false,
              catalogError = "Offline-Modus / Abruf fehlgeschlagen: ${ex.message}",
              lastDecision = "Skill-Katalog nutzt lokalen Cache (${cached.size} Einträge).",
            )
          }
        },
      )
    }
  }

  fun toggleCommunitySkillsOptIn(enabled: Boolean) {
    uiPrefs.edit().putBoolean("community_skills_opt_in", enabled).apply()
    _state.update {
      it.copy(
        communitySkillsOptIn = enabled,
        lastDecision = if (enabled) {
          "Community-Skills bewusst freigegeben (Sicherheitsprüfung bleibt aktiv)."
        } else {
          "Community-Skills gesperrt (nur offizielle Pollen-Skills)."
        },
      )
    }
    if (_state.value.catalogItems.isNotEmpty()) {
      refreshSkillCatalog()
    }
  }

  fun installHubSkill(item: SkillCatalogItem, holdDurationS: Double? = null, command: List<Double>? = null) {
    viewModelScope.launch {
      val duckId = currentDuckId()
      val res = skillRegistry.installFromHub(
        duckId = duckId,
        item = item,
        rpc = wifiRpcAdapter,
        robotModelApi = _state.value.capabilities.modelApi.coerceAtLeast(1),
        communityAllowed = _state.value.communitySkillsOptIn,
        onProgress = { prog ->
          _state.update { it.copy(skillInstallProgress = prog) }
        },
      )
      res.fold(
        onSuccess = { rec ->
          _state.update {
            it.copy(
              installedSkills = skillRegistry.listInstalled(duckId),
              skillInstallProgress = null,
              lastReply = "Skill „${rec.name}“ sicher installiert (kein automatischer Start).",
              lastDecision = "Skill ${rec.name} installiert & über robot.skills verifiziert.",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              skillInstallProgress = null,
              lastReply = "Installation abgelehnt: ${ex.message}",
              lastDecision = "Skill-Installation gestoppt: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun uninstallSkill(skillName: String) {
    viewModelScope.launch {
      val duckId = currentDuckId()
      val res = skillRegistry.uninstallSkill(duckId, skillName, wifiRpcAdapter)
      res.fold(
        onSuccess = {
          _state.update {
            it.copy(
              installedSkills = skillRegistry.listInstalled(duckId),
              lastDecision = "Skill „$skillName“ von der Ente entfernt.",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              lastReply = "Entfernen fehlgeschlagen: ${ex.message}",
              lastDecision = "Skill-Deinstallation fehlgeschlagen: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun executeInstalledSkill(skill: InstalledSkillRecord, command: List<Double>? = null) {
    viewModelScope.launch {
      val duckId = currentDuckId()
      val catalogMatch = _state.value.catalogItems.firstOrNull {
        it.name.equals(skill.name, ignoreCase = true) || (skill.repoId != null && it.repoId == skill.repoId)
      }
      val fallbackApi = skill.modelApi.coerceAtLeast(1)
      val fallbackManifest = PolicyManifest(
        schemaVersion = 2,
        name = skill.name,
        robotModel = "microduck",
        modelApi = fallbackApi,
        layout = if (fallbackApi >= 3) "mouth-v1" else null,
        obsDim = if (fallbackApi >= 3) 65 else 61,
        actionDim = if (fallbackApi >= 3) 15 else 14,
        isRecurrent = fallbackApi == 2,
        entryPose = skill.entryPose.ifBlank { "standing" },
        kind = skill.kind.ifBlank { "episodic" },
        mouth = if (fallbackApi >= 3) "policy" else null,
        commandEncoding = "constant",
        commandDefault = emptyList(),
        commandMin = null,
        commandMax = null,
        unwindCommand = null,
        holdSecondsDefault = if (skill.kind.equals("perpetual", ignoreCase = true)) 3.0 else null,
        onnxFile = "${skill.skillId}.onnx",
        onnxSha256 = skill.onnxSha256,
        previewPath = null,
        testedOnHardware = null,
        fromFallback = false,
      )
      val item = catalogMatch ?: SkillCatalogItem(
        repoId = skill.repoId ?: "local/${skill.skillId}",
        name = skill.name,
        author = if (skill.origin == SkillOrigin.OFFICIAL) "pollen-robotics" else "local",
        descriptionDe = "Installierter Skill „${skill.name}“",
        category = "Trick",
        sha = null,
        downloads = null,
        likes = null,
        lastModified = null,
        license = null,
        previewUrl = null,
        onnxFilename = "${skill.skillId}.onnx",
        onnxSizeBytes = null,
        onnxSha256 = skill.onnxSha256,
        manifest = fallbackManifest,
        origin = skill.origin,
        compatStatus = org.microduck.companion.core.SkillCompatStatus.COMPATIBLE,
        compatReasonDe = "Installiert",
        hwVerification = org.microduck.companion.core.HardwareVerification.UNKNOWN,
        hasForbiddenFiles = false,
      )
      val res = skillRegistry.executeSkill(
        duckId = duckId,
        item = item,
        rpc = wifiRpcAdapter,
        posture = _state.value.posture,
        mode = _state.value.capabilities.mode,
        busy = _state.value.activeSequenceId != null,
        movementAllowed = safety.operatingLevel.level >= OperatingLevel.SUPERVISED_PLAY.level,
        arbiter = priorityArbiter,
        command = command,
      )
      res.fold(
        onSuccess = {
          _state.update {
            it.copy(
              lastReply = "Skill „${skill.name}“ gesendet & angenommen!",
              lastDecision = "robot.do(${skill.name}) erfolgreich ausgeführt.",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              lastReply = "Skill nicht gestartet: ${ex.message}",
              lastDecision = "Skill-Precondition blockiert: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun toggleFavoriteSkill(skillId: String) {
    val duckId = currentDuckId()
    skillRegistry.toggleFavorite(duckId, skillId)
    val favs = skillRegistry.getFavorites(duckId)
    _state.update {
      it.copy(
        favoriteSkills = favs,
        installedSkills = skillRegistry.listInstalled(duckId),
      )
    }
  }

  // ── Feature 7: Local ONNX Import & Visual Sequence Editor ────────────────

  fun importLocalOnnxUri(uri: Uri?) {
    if (uri == null) return
    viewModelScope.launch(Dispatchers.IO) {
      val duckId = currentDuckId()
      val cr = getApplication<Application>().contentResolver
      val maxBytes = SkillSecurityValidator.MAX_ONNX_BYTES
      var displayName: String? = null
      var declaredSize = -1L
      runCatching {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
          if (cursor.moveToFirst()) {
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) declaredSize = cursor.getLong(sizeIdx)
          }
        }
      }
      if (declaredSize > maxBytes) {
        val msg = "ONNX-Import abgelehnt: Datei ist zu groß (${declaredSize / (1024 * 1024)} MiB, Limit: ${maxBytes / (1024 * 1024)} MiB)."
        _state.update { it.copy(lastReply = msg, lastDecision = msg) }
        return@launch
      }
      val rawName = (displayName ?: uri.lastPathSegment ?: "custom_skill")
        .substringAfterLast('/')
        .substringBeforeLast('.')
        .ifBlank { "custom_skill" }
      val bytes = try {
        cr.openInputStream(uri)?.use { input ->
          val baos = ByteArrayOutputStream(minOf(declaredSize.coerceAtLeast(16_384L), 1_048_576L).toInt())
          val buf = ByteArray(8192)
          var total = 0L
          val hardCap = maxBytes + 1L
          while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total >= hardCap) {
              val msg = "ONNX-Import abgebrochen: Datei überschreitet das Sicherheitslimit von ${maxBytes / (1024 * 1024)} MiB."
              _state.update { it.copy(lastReply = msg, lastDecision = msg) }
              return@launch
            }
            baos.write(buf, 0, n)
          }
          baos.toByteArray()
        }
      } catch (e: Exception) {
        _state.update { it.copy(lastReply = "Datei konnte nicht gelesen werden: ${e.message}") }
        return@launch
      }
      if (bytes == null || bytes.isEmpty()) {
        _state.update { it.copy(lastReply = "Leere oder unlesbare ONNX-Datei.") }
        return@launch
      }
      val res = skillRegistry.registerLocalImport(
        duckId = duckId,
        name = rawName,
        onnxBytes = bytes,
        manifest = null,
        robotModelApi = _state.value.capabilities.modelApi.coerceAtLeast(1),
      )
      res.fold(
        onSuccess = { rec ->
          _state.update {
            it.copy(
              installedSkills = skillRegistry.listInstalled(duckId),
              lastReply = "Eigenes Modell „${rec.name}“ (API ${rec.modelApi}) validiert & importiert!",
              lastDecision = "ONNX-Import bestanden: ${rec.name} (${bytes.size / 1024} KiB, SHA-256 geprüft).",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              lastReply = "ONNX-Import abgelehnt: ${ex.message}",
              lastDecision = "ONNX-Sicherheitsprüfung abgelehnt: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun importFromHfRepo(repoId: String) {
    val clean = repoId.trim()
    viewModelScope.launch {
      _state.update { it.copy(catalogLoading = true, catalogError = null) }
      val res = hfSkillCatalog.fetchRepoDetails(
        repoId = clean,
        robotModelApi = _state.value.capabilities.modelApi.coerceAtLeast(1),
        communityAllowed = _state.value.communitySkillsOptIn,
      )
      res.fold(
        onSuccess = { item ->
          _state.update { st ->
            val merged = (listOf(item) + st.catalogItems.filterNot { it.repoId == item.repoId })
            st.copy(
              catalogItems = merged,
              catalogLoading = false,
              lastReply = "Repository „${item.repoId}“ geprüft (${item.compatStatus.labelDe}).",
              lastDecision = "HF-Import geprüft: ${item.repoId} – ${item.compatReasonDe}",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              catalogLoading = false,
              catalogError = "HF-Import fehlgeschlagen: ${ex.message}",
              lastDecision = "HF-Repository abgelehnt: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun saveCustomSequence(sequence: CustomTrickSequence) {
    val duckId = currentDuckId()
    val res = sequenceStore.saveSequence(duckId, sequence)
    res.fold(
      onSuccess = { saved ->
        _state.update {
          it.copy(
            customSequences = sequenceStore.listSequences(duckId),
            lastReply = "Ablauf „${saved.name}“ gespeichert (${saved.steps.size} Schritte).",
            lastDecision = "App-Ablauf „${saved.name}“ validiert & gesichert.",
          )
        }
      },
      onFailure = { ex ->
        _state.update {
          it.copy(
            lastReply = "Ablauf abgelehnt: ${ex.message}",
            lastDecision = "Ablauf-Validierung fehlgeschlagen: ${ex.message}",
          )
        }
      },
    )
  }

  fun deleteCustomSequence(sequenceId: String) {
    val duckId = currentDuckId()
    sequenceStore.deleteSequence(duckId, sequenceId)
    _state.update {
      it.copy(
        customSequences = sequenceStore.listSequences(duckId),
        lastDecision = "Ablauf „$sequenceId“ gelöscht.",
      )
    }
  }

  fun runCustomSequence(sequence: CustomTrickSequence) {
    val check = sequenceStore.validate(sequence)
    if (!check.ok) {
      _state.update { it.copy(lastReply = check.primaryMessageDe, lastDecision = check.primaryMessageDe) }
      return
    }
    val blockReason = checkMotionAllowed(OperatingLevel.SEATED_COMPANION, ControlPriority.EXPLICIT_SKILL, "Ablauf „${sequence.name}“")
    if (blockReason != null) {
      _state.update { it.copy(lastReply = blockReason, lastDecision = blockReason) }
      return
    }
    if (!priorityArbiter.claim(ControlPriority.EXPLICIT_SKILL)) {
      _state.update { it.copy(lastReply = "Ablauf blockiert – manuelle Steuerung oder STOPP aktiv.") }
      return
    }
    sequenceRunJob?.cancel()
    _state.update {
      it.copy(
        activeSequenceId = sequence.id,
        lastReply = "Starte Ablauf „${sequence.name}“ (jederzeit abbrechbar) …",
        lastDecision = "Ablauf „${sequence.name}“ läuft (${sequence.steps.size} Schritte × ${sequence.repeatCount}).",
      )
    }
    sequenceRunJob = viewModelScope.launch {
      try {
        for (rep in 1..sequence.repeatCount) {
          for (step in sequence.steps) {
            if (!isActive || !priorityArbiter.canAct(ControlPriority.EXPLICIT_SKILL)) break
            when (step.action) {
              "head_tilt" -> { curHeadRoll = 0.35f; sendCurrentHeadPose() }
              "nod" -> triggerBuiltinSkill("nod")
              "shake_no" -> dispatchRpc("robot.do", mapOf("skill" to "no"))
              "quack" -> dispatchRpc("robot.sound", mapOf("tag" to "chirp"))
              "look_center", "center_head" -> { curHeadPitch = -0.34f; curHeadYaw = 0f; curHeadRoll = 0f; sendCurrentHeadPose() }
              "look_left" -> { curHeadYaw = 0.55f; sendCurrentHeadPose() }
              "look_right" -> { curHeadYaw = -0.55f; sendCurrentHeadPose() }
              "look_up" -> { curHeadPitch = -0.52f; sendCurrentHeadPose() }
              "look_down" -> { curHeadPitch = 0.15f; sendCurrentHeadPose() }
              "beak_open" -> dispatchRpc("robot.mouth", mapOf("open" to 1.0), continuousNotify = true)
              "beak_close" -> dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
              "flashlight_on" -> dispatchRpc("robot.flashlight", mapOf("on" to true))
              "flashlight_off" -> dispatchRpc("robot.flashlight", mapOf("on" to false))
              "pause" -> Unit
              else -> dispatchRpc("robot.do", mapOf("skill" to step.action))
            }
            delay(step.durationMs.toLong().coerceIn(100L, 10_000L))
          }
        }
      } finally {
        priorityArbiter.release(ControlPriority.EXPLICIT_SKILL)
        _state.update {
          it.copy(
            activeSequenceId = null,
            lastDecision = "Ablauf „${sequence.name}“ beendet.",
          )
        }
      }
    }
  }

  fun stopCustomSequence() {
    sequenceRunJob?.cancel()
    sequenceRunJob = null
    priorityArbiter.release(ControlPriority.EXPLICIT_SKILL)
    _state.update {
      it.copy(
        activeSequenceId = null,
        lastReply = "Ablauf sofort abgebrochen.",
        lastDecision = "Ablauf manuell gestoppt.",
      )
    }
  }

  // ── Feature 1 & 6: Controller Modes, Coordinated Grab & Bindings ─────────

  fun selectDpadMode(mode: ControllerDpadMode) {
    _state.update { it.copy(activeDpadMode = mode) }
  }

  fun refreshPadBindings() {
    viewModelScope.launch {
      val caps = _state.value.capabilities
      val skills = (caps.builtInSkills + caps.installedSkills).toSet()
      val res = controllerConfig.readBindings(wifiRpcAdapter, skills)
      res.fold(
        onSuccess = { list ->
          _state.update {
            it.copy(
              padBindings = list,
              lastDecision = "Controller-Tastenbelegung live von der Ente ausgelesen.",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(lastDecision = "Tastenbelegung nicht live erreichbar (${ex.message}) – zeige Standardwerte.")
          }
        },
      )
    }
  }

  fun bindPadButton(button: String, skill: String) {
    viewModelScope.launch {
      val res = controllerConfig.bindButton(wifiRpcAdapter, button, skill)
      res.fold(
        onSuccess = { updated ->
          _state.update { st ->
            st.copy(
              padBindings = st.padBindings.map { if (it.button == updated.button) updated else it },
              lastReply = "Taste „${updated.button.uppercase()}“ neu belegt: ${updated.skill.ifBlank { "(frei)" }}.",
              lastDecision = "pad.bind(${updated.button} -> ${updated.skill}) bestätigt.",
            )
          }
        },
        onFailure = { ex ->
          _state.update {
            it.copy(
              lastReply = "Tastenbelegung abgelehnt: ${ex.message}",
              lastDecision = "pad.bind Fehler: ${ex.message}",
            )
          }
        },
      )
    }
  }

  fun resetPadButton(button: String) {
    viewModelScope.launch {
      val res = controllerConfig.resetButton(wifiRpcAdapter, button)
      res.fold(
        onSuccess = { updated ->
          _state.update { st ->
            st.copy(
              padBindings = st.padBindings.map { if (it.button == updated.button) updated else it },
              lastDecision = "Taste „${updated.button.uppercase()}“ auf Werkseinstellung zurückgesetzt.",
            )
          }
        },
        onFailure = { ex ->
          _state.update { it.copy(lastDecision = "Zurücksetzen fehlgeschlagen: ${ex.message}") }
        },
      )
    }
  }

  fun resetAllPadButtons() {
    viewModelScope.launch {
      val res = controllerConfig.resetAllButtons(wifiRpcAdapter)
      res.fold(
        onSuccess = { list ->
          _state.update {
            it.copy(
              padBindings = list,
              lastReply = "Alle Controller-Tasten auf Werkseinstellung zurückgesetzt.",
              lastDecision = "Alle 6 konfigurierbaren Tasten zurückgesetzt.",
            )
          }
        },
        onFailure = { ex ->
          _state.update { it.copy(lastDecision = "Werksreset fehlgeschlagen: ${ex.message}") }
        },
      )
    }
  }

  fun applyControllerProfile(profile: ControllerProfile) {
    viewModelScope.launch {
      val caps = _state.value.capabilities
      val avail = (caps.builtInSkills + caps.installedSkills).toSet()
      val outcome = controllerConfig.applyProfile(
        duckId = currentDuckId(),
        profileId = profile.id,
        rpc = wifiRpcAdapter,
        availableSkills = avail,
      )
      _state.update {
        it.copy(
          padBindings = if (outcome.verifiedBindings.isNotEmpty()) outcome.verifiedBindings else it.padBindings,
          lastReply = outcome.messageDe,
          lastDecision = outcome.messageDe,
        )
      }
    }
  }

  fun createControllerProfile(name: String) {
    val duckId = currentDuckId()
    val currentMap = _state.value.padBindings.associate { it.button to it.skill }
    val res = controllerConfig.createProfile(duckId, name, currentMap)
    res.fold(
      onSuccess = { created ->
        _state.update {
          it.copy(
            controllerProfiles = controllerConfig.listProfiles(duckId),
            lastReply = "Controller-Profil „${created.name}“ gespeichert.",
            lastDecision = "Profil „${created.name}“ erstellt.",
          )
        }
      },
      onFailure = { ex ->
        _state.update { it.copy(lastReply = "Profil nicht gespeichert: ${ex.message}") }
      },
    )
  }

  fun deleteControllerProfile(profileId: String) {
    val duckId = currentDuckId()
    controllerConfig.deleteProfile(duckId, profileId)
    _state.update {
      it.copy(
        controllerProfiles = controllerConfig.listProfiles(duckId),
        lastDecision = "Eigenes Controller-Profil entfernt.",
      )
    }
  }

  fun triggerCoordinatedGrab() {
    val blockReason = checkMotionAllowed(OperatingLevel.SUPERVISED_PLAY, ControlPriority.EXPLICIT_SKILL, "Aufheben (ground_pick)")
    if (blockReason != null) {
      _state.update { it.copy(lastReply = blockReason, lastDecision = blockReason) }
      return
    }
    dispatchRpc("robot.do", mapOf("skill" to "ground_pick"))
    _state.update {
      it.copy(
        lastReply = "Aufheben (ground_pick) gestartet – zum Loslassen gleich „Schnabel öffnen“ nutzen!",
        lastDecision = "Koordiniertes Greifen (robot.do ground_pick) gesendet.",
      )
    }
  }

  fun triggerOpenBeak() {
    viewModelScope.launch {
      dispatchRpc("robot.mouth", mapOf("open" to 1.0), continuousNotify = true)
      _state.update {
        it.copy(
          lastReply = "Schnabel geöffnet (Gegenstand loslassen).",
          lastDecision = "robot.mouth(open=1.0) gesendet.",
        )
      }
      delay(1_200L)
      dispatchRpc("robot.mouth", mapOf("open" to 0.0), continuousNotify = true)
    }
  }

  // ══════════════════════════════════════════════════════════════════════════
  // v4.0 Living Companion Actions: Pocket Mode, Auto-Reconnect, Proactive Pet,
  // Episodic Memory, Offline Visual Object Recognition, Unified Tricks & Speech Play
  // ══════════════════════════════════════════════════════════════════════════

  fun togglePocketMode() {
    val cur = _state.value
    val next = v4Coordinator.togglePocketMode(
      context = getApplication(),
      liveActive = cur.liveConnected,
      language = cur.language,
    )
    _state.update {
      it.copy(
        pocketModeActive = next.active,
        pocketStatusDe = next.statusDe,
        lastDecision = next.statusDe,
      )
    }
  }

  fun setAutoReconnect(enabled: Boolean) {
    uiPrefs.edit().putBoolean("auto_reconnect_enabled", enabled).apply()
    v4Coordinator.setAutoReconnect(enabled)
    _state.update {
      it.copy(
        connectionSupervisor = v4Coordinator.connectionSupervisor.currentState(),
        lastDecision = if (enabled) {
          "Auto-Reconnect aktiviert (Exponentieller Backoff, keine Bewegungs-Wiederholung)."
        } else {
          "Auto-Reconnect deaktiviert."
        },
      )
    }
  }

  fun cancelAutoReconnect() {
    v4Coordinator.cancelAutoReconnect()
    _state.update {
      it.copy(
        connectionSupervisor = v4Coordinator.connectionSupervisor.currentState(),
        lastDecision = "Automatische Wiederverbindung abgebrochen.",
      )
    }
  }

  private fun buildProactiveTickContext(): ProactiveTickContext {
    val st = _state.value
    return ProactiveTickContext(
      connected = st.liveDuckConnected,
      operatingLevel = safety.operatingLevel,
      recognizedPersonName = st.recognizedPersonName.takeIf { it.isNotBlank() },
      conversationActive = st.liveConnected || st.localListening || st.localSpeaking,
    )
  }

  private fun startProactivePetLoop() {
    v4Coordinator.setProactivePetEnabled(
      enabled = true,
      scope = viewModelScope,
      contextProvider = { buildProactiveTickContext() },
      onActionEvaluated = { action ->
        if (action.kind != ProactiveActionKind.NONE) {
          executeProactiveAction(action)
        }
      },
    )
  }

  private fun executeProactiveAction(action: ProactiveAction, surfaceWhenNone: Boolean = false) {
    if (action.kind == ProactiveActionKind.NONE) {
      if (surfaceWhenNone) {
        _state.update { it.copy(lastProactiveNote = action.reasonDe) }
      }
      return
    }
    if (safety.operatingLevel.level < OperatingLevel.SEATED_COMPANION.level) return
    if (!priorityArbiter.canAct(ControlPriority.AUTONOMOUS)) return

    // Strictly seated head/chirp gestures ONLY — NEVER walking!
    when (action.gesture) {
      "head_tilt" -> {
        curHeadRoll = 0.28f
        sendCurrentHeadPose()
      }
      "nod" -> triggerBuiltinSkill("nod")
      "look_around" -> {
        curHeadYaw = if (curHeadYaw >= 0f) -0.35f else 0.35f
        sendCurrentHeadPose()
      }
      "look_center" -> {
        curHeadPitch = -0.34f
        curHeadYaw = 0f
        curHeadRoll = 0f
        sendCurrentHeadPose()
      }
    }
    if (action.soundTag == "chirp" || action.soundTag == "greet") {
      dispatchRpc("robot.sound", mapOf("tag" to "chirp"), surfaceErrors = false)
    }
    if (action.kind == ProactiveActionKind.SPOKEN_REMARK && !action.utteranceDe.isNullOrBlank()) {
      speakReplyWithBeak(action.utteranceDe)
    }
    _state.update {
      it.copy(
        lastProactiveNote = action.reasonDe,
        lastDecision = "Proaktives Haustier: ${action.reasonDe}",
      )
    }
  }

  fun toggleProactivePet(enabled: Boolean) {
    uiPrefs.edit().putBoolean("proactive_pet_enabled", enabled).apply()
    if (enabled) {
      startProactivePetLoop()
    } else {
      v4Coordinator.setProactivePetEnabled(
        enabled = false,
        scope = viewModelScope,
        contextProvider = { buildProactiveTickContext() },
        onActionEvaluated = {},
      )
    }
    val note = if (enabled) {
      "Lebendiges Haustier aktiv (sanfte Kopf- & Zwitscher-Impulse alle 20 s, niemals Laufen)."
    } else {
      "Lebendiges Haustier pausiert."
    }
    _state.update {
      it.copy(
        proactivePetEnabled = enabled,
        lastProactiveNote = note,
        lastDecision = note,
      )
    }
  }

  fun runProactivePetTickNow() {
    val action = v4Coordinator.runProactiveTickNow(buildProactiveTickContext())
    executeProactiveAction(action, surfaceWhenNone = true)
  }

  fun addEpisodicMemory(summary: String, personName: String = "", objectLabel: String = "") {
    val clean = summary.trim()
    if (clean.isEmpty()) return
    val snap = pet.snapshot()
    db.addEpisode(
      summary = clean,
      personName = personName.trim().takeIf { it.isNotEmpty() },
      objectLabel = objectLabel.trim().takeIf { it.isNotEmpty() },
      mood = snap.mood.name,
    )
    _state.update {
      it.copy(
        episodes = db.listEpisodes(),
        lastReply = "Erlebnis gespeichert: „$clean“ (faktentreu, ohne Erfinden).",
        lastDecision = "Episodische Erinnerung lokal gespeichert.",
      )
    }
  }

  fun deleteEpisodicMemory(id: String) {
    db.deleteEpisode(id)
    _state.update {
      it.copy(
        episodes = db.listEpisodes(),
        lastDecision = "Episodische Erinnerung gelöscht.",
      )
    }
  }

  fun learnVisualObjectFromPhoto(label: String, uri: Uri?) {
    if (uri == null) return
    val cleanLabel = label.trim().ifEmpty { "Lieblingsding" }
    _state.update { it.copy(visualObjectStatus = "Lerne „$cleanLabel“ offline (< 15 ms)…") }
    viewModelScope.launch {
      val bytes = withContext(Dispatchers.IO) {
        runCatching {
          getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
      }
      if (bytes == null || bytes.isEmpty()) {
        _state.update {
          it.copy(
            visualObjectStatus = "Foto konnte nicht gelesen werden.",
            lastDecision = "Offline-Objektlernen abgebrochen (leeres Foto).",
          )
        }
        return@launch
      }
      val (profile, statusDe) = withContext(Dispatchers.Default) {
        v4Coordinator.learnVisualObjectFromJpeg(cleanLabel, bytes, db)
      }
      if (profile != null) {
        db.upsertObject(profile.objectId, profile.label, "visuell-96d", listOf(profile.vector))
      }
      _state.update {
        it.copy(
          objects = db.listObjects(),
          visualObjectProfilesCount = db.listObjectVisualVectors().size,
          visualObjectStatus = statusDe,
          lastReply = statusDe,
          lastDecision = statusDe,
        )
      }
    }
  }

  fun recognizeVisualObjectFromPhoto(uri: Uri?) {
    if (uri == null) return
    _state.update { it.copy(visualObjectStatus = "Prüfe Foto 100 % offline (< 15 ms)…") }
    viewModelScope.launch {
      val bytes = withContext(Dispatchers.IO) {
        runCatching {
          getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
      }
      if (bytes == null || bytes.isEmpty()) {
        _state.update {
          it.copy(
            visualObjectStatus = "Foto konnte nicht gelesen werden.",
            lastDecision = "Offline-Objekterkennung abgebrochen (leeres Foto).",
          )
        }
        return@launch
      }
      val summary = withContext(Dispatchers.Default) {
        v4Coordinator.recognizeVisualObjectFromJpeg(bytes, db)
      }
      _state.update {
        it.copy(
          visualObjectProfilesCount = db.listObjectVisualVectors().size,
          visualObjectStatus = summary.statusDe,
          lastReply = summary.replyDe,
          lastDecision = summary.statusDe,
        )
      }
    }
  }

  fun saveUnifiedTrick(
    sequence: CustomTrickSequence,
    voiceTrigger: String,
    padButton: String? = null,
  ) {
    val duckId = currentDuckId()
    val res = sequenceStore.saveSequence(duckId, sequence)
    res.fold(
      onSuccess = { saved ->
        val cleanTrigger = voiceTrigger.trim()
        val cleanButton = padButton?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTrigger.isNotEmpty()) {
          val stepsJson = JSONArray().apply {
            saved.steps.forEach { step ->
              put(
                JSONObject().apply {
                  put("action", step.action)
                  put("labelDe", step.labelDe)
                  put("durationMs", step.durationMs)
                }
              )
            }
          }.toString()
          db.upsertRoutine(
            id = "seq-${saved.id}",
            phrase = cleanTrigger,
            actions = saved.steps.map { it.action },
            source = "unified_trick",
            controllerButton = cleanButton,
            sequenceStepsJson = stepsJson,
          )
        }
        if (cleanButton != null && _state.value.liveDuckConnected) {
          bindPadButton(cleanButton, saved.id)
        }
        val triggerInfo = if (cleanTrigger.isNotEmpty()) " + Sprach-Trigger „$cleanTrigger“" else ""
        _state.update {
          it.copy(
            customSequences = sequenceStore.listSequences(duckId),
            routines = db.listRoutines(),
            lastReply = "Trick „${saved.name}“ gespeichert (${saved.steps.size} Schritte$triggerInfo).",
            lastDecision = "Unified Trick „${saved.name}“ gesichert$triggerInfo.",
          )
        }
      },
      onFailure = { ex ->
        _state.update {
          it.copy(
            lastReply = "Trick abgelehnt: ${ex.message}",
            lastDecision = "Unified-Trick-Validierung fehlgeschlagen: ${ex.message}",
          )
        }
      },
    )
  }

  fun startSpeechPlay(activity: SpeechPlayActivity) {
    val lang = _state.value.language
    val card = v4Coordinator.startSpeechPlay(activity, lang)
    val prompt = v4Coordinator.formatPromptCard(card)
    _state.update {
      it.copy(
        speechPlayActivity = activity,
        speechPlayPrompt = prompt,
        speechPlayDisclaimer = card.disclaimer,
        lastReply = prompt,
        lastDecision = "Sprachspiel gestartet: ${activity.id} (${lang.code})",
      )
    }
  }

  fun nextSpeechPlayPrompt() {
    val lang = _state.value.language
    val act = _state.value.speechPlayActivity ?: SpeechPlayActivity.VOCAB_EXPLORER
    val card = if (_state.value.speechPlayActivity == null) {
      v4Coordinator.startSpeechPlay(act, lang)
    } else {
      v4Coordinator.nextSpeechPlayPrompt(lang)
    }
    val prompt = v4Coordinator.formatPromptCard(card)
    _state.update {
      it.copy(
        speechPlayActivity = card.activity,
        speechPlayPrompt = prompt,
        speechPlayDisclaimer = card.disclaimer,
        lastReply = prompt,
        lastDecision = "Sprachspiel nächste Karte (#${card.roundIndex + 1}).",
      )
    }
  }

  fun praiseSpeechPlay() {
    val lang = _state.value.language
    // Safe celebratory seated reaction (nod + soft chirp, NEVER walking)
    if (safety.operatingLevel.level >= OperatingLevel.SEATED_COMPANION.level) {
      triggerBuiltinSkill("nod")
      dispatchRpc("robot.sound", mapOf("tag" to "chirp"), surfaceErrors = false)
    }
    val praiseText = when (lang) {
      SupportedLanguage.EN -> "Awesome job! The duck nods happily."
      SupportedLanguage.FR -> "Bravo ! Le canard hoche la tête avec joie."
      SupportedLanguage.ES -> "¡Muy bien! El pato asiente contento."
      SupportedLanguage.ZH -> "太棒了！小鸭开心地为你点头。"
      SupportedLanguage.DE -> "Brav gemacht! Die Ente nickt fröhlich."
    }
    _state.update {
      it.copy(
        lastReply = praiseText,
        lastDecision = "Sprachspiel Lob & Nicken ausgelöst.",
      )
    }
  }

  override fun onCleared() {
    modelDownloadJobs.values.forEach { it.cancel() }
    modelDownloadJobs.clear()
    v4Coordinator.shutdown()
    cancelAllActiveMotionJobs()
    telemetryJob?.cancel()
    stt.stopListening()
    duckAudio.disconnect()
    mediaProxy.close()
    wifiLane.disconnect()
    liveClient.disconnect()
    liteRt.closeEngine()
    faceRec.close()
    tts.shutdown()
    db.close()
    super.onCleared()
  }
}
