/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.abs

class V3ArchitectureAndSkillsTest {

  private class FakeRobotRpc(
    override var isConnected: Boolean = true,
    private val handler: (String, JSONObject?) -> Result<JSONObject>,
  ) : RobotRpcClient {
    val recordedCalls = mutableListOf<Pair<String, JSONObject?>>()

    override suspend fun call(
      method: String,
      params: JSONObject?,
      timeoutMs: Long,
    ): Result<JSONObject> {
      recordedCalls.add(method to params)
      if (!isConnected) return Result.failure(IOException("disconnected"))
      return handler(method, params)
    }
  }

  // ===============================================================================================
  // T02 & T41: Multi-Duck Isolation & Registry
  // ===============================================================================================

  @Test
  fun multiDuckProfilesAndPerDuckStoresAreStrictlyIsolated() = runTest {
    val duckStore = InMemoryKeyValueStore()
    val registry = SavedDuckRegistry(duckStore)

    registry.saveProfile(SavedDuckProfile("duck_alpha", "Alpha Ente", "SN-001", "192.168.1.10", "duck-aa11", 1000L))
    registry.saveProfile(SavedDuckProfile("duck_beta", "Beta Ente", "SN-002", "192.168.1.11", "duck-bb22", 2000L))

    assertEquals(2, registry.listProfiles().size)
    assertEquals("duck_beta", registry.listProfiles().first().id)

    // Settings isolation
    val settingsRepo = RobotSettingsRepository(InMemoryKeyValueStore())
    settingsRepo.setLocalValue("duck_alpha", "app.face_gaze_smoothing", "0.75")
    settingsRepo.setLocalValue("duck_beta", "app.face_gaze_smoothing", "0.20")
    assertEquals(0.75f, settingsRepo.getFloat("duck_alpha", "app.face_gaze_smoothing"), 1e-4f)
    assertEquals(0.20f, settingsRepo.getFloat("duck_beta", "app.face_gaze_smoothing"), 1e-4f)

    // Favorites & installed skills isolation
    val skillStore = SkillRegistryStore(InMemoryKeyValueStore())
    assertTrue(skillStore.toggleFavorite("duck_alpha", "polite-bow"))
    assertTrue("polite-bow" in skillStore.getFavorites("duck_alpha"))
    assertFalse("polite-bow" in skillStore.getFavorites("duck_beta"))

    // Controller profiles isolation
    val padMgr = ControllerConfigManager(InMemoryKeyValueStore())
    val created = padMgr.createProfile(
      "duck_alpha",
      "Mein Alpha Profil",
      mapOf("a" to "sit_toggle", "b" to "excited", "x" to "yes", "y" to "no", "lb" to "yes", "rb" to "no"),
    )
    assertTrue(created.isSuccess)
    assertTrue(padMgr.listProfiles("duck_alpha").any { it.name == "Mein Alpha Profil" })
    assertFalse(padMgr.listProfiles("duck_beta").any { it.name == "Mein Alpha Profil" })

    // Visual sequence isolation
    val seqStore = VisualSequenceEditorStore(InMemoryKeyValueStore())
    val customSeq = CustomTrickSequence(
      id = "seq_alpha_1",
      name = "Alpha Tanz",
      steps = listOf(SequenceStep("nod", "Nicken", 600), SequenceStep("chirp", "Quaken", 400)),
      repeatCount = 1,
    )
    assertTrue(seqStore.saveSequence("duck_alpha", customSeq).isSuccess)
    assertTrue(seqStore.listSequences("duck_alpha").any { it.id == "seq_alpha_1" })
    assertFalse(seqStore.listSequences("duck_beta").any { it.id == "seq_alpha_1" })
  }

  // ===============================================================================================
  // ControlPriorityArbiter & RobotCapabilityDiscovery
  // ===============================================================================================

  @Test
  fun controlPriorityArbiterEnforces7TiersManualHoldAndEmergencyStop() {
    val arbiter = ControlPriorityArbiter(manualPreemptHoldMs = 2_500L)

    assertEquals(7, ControlPriority.entries.size)
    assertTrue(arbiter.claim(ControlPriority.ATTENTION_TRACKING, nowMs = 1_000L))
    // Lower priority cannot preempt higher priority
    assertFalse(arbiter.claim(ControlPriority.AI_AGENT, nowMs = 1_100L))
    // Higher priority manual user preempts tracking
    assertTrue(arbiter.claim(ControlPriority.MANUAL_USER, nowMs = 1_200L))
    arbiter.release(ControlPriority.MANUAL_USER)

    // Still blocked during 2500 ms manual cooldown hold
    assertFalse(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 2_000L))
    assertFalse(arbiter.canAct(ControlPriority.EXPLICIT_SKILL, nowMs = 3_699L))
    assertTrue(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 3_700L))

    // Emergency stop blocks everything below EMERGENCY_STOP until explicitly cleared
    arbiter.onEmergencyStop(nowMs = 4_000L)
    assertFalse(arbiter.canAct(ControlPriority.MANUAL_USER, nowMs = 4_100L))
    assertFalse(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 10_000L))
    assertTrue(arbiter.canAct(ControlPriority.HARDWARE_SAFETY, nowMs = 4_100L))

    arbiter.clearEmergencyStop()
    assertTrue(arbiter.canAct(ControlPriority.MANUAL_USER, nowMs = 4_200L))
    assertFalse(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 5_000L))
    assertTrue(arbiter.canAct(ControlPriority.ATTENTION_TRACKING, nowMs = 6_600L))
  }

  @Test
  fun capabilityDiscoveryParsesLiveRpcAndSimulatedSnapshot() = runTest {
    val rpc = FakeRobotRpc(isConnected = true) { method, params ->
      when (method) {
        "system.info" -> Result.success(JSONObject().put("firmware_version", "0.26.2"))
        "robot.modelApi" -> Result.success(JSONObject().put("model_api", 3))
        "robot.skills" -> Result.success(
          JSONObject()
            .put("built_in", JSONArray(listOf("sit_toggle", "ground_pick")))
            .put("installed", JSONArray(listOf("object-grasp-v2")))
        )
        "robot.mode" -> Result.success(JSONObject().put("mode", "walk"))
        "robot.volume" -> Result.success(JSONObject().put("volume", 75))
        "pad.status" -> Result.success(JSONObject().put("status", "connected"))
        "detector.check" -> {
          val target = params?.optString("target")
          Result.success(JSONObject().put("available", target == "person"))
        }
        else -> Result.success(JSONObject())
      }
    }

    val discovery = RobotCapabilityDiscovery()
    val snap = discovery.discover(rpc)
    assertTrue(snap.connected)
    assertEquals("0.26.2", snap.firmwareVersion)
    assertEquals(3, snap.modelApi)
    assertTrue(snap.hasPersonDetector)
    assertFalse(snap.hasDuckDetector)
    assertEquals(75, snap.volume)
    assertEquals("walk", snap.mode)
    assertTrue("object-grasp-v2" in snap.installedSkills)
    assertEquals(
      CapabilityStatus.AVAILABLE,
      snap.capabilities.first { it.id == "mouth_v1_policies" }.status,
    )
    assertEquals(
      CapabilityStatus.MISSING_MODEL,
      snap.capabilities.first { it.id == "duck_detector" }.status,
    )

    val sim = discovery.simulatedSnapshot()
    assertTrue(sim.isSimulated)
    assertTrue(sim.connected)
    assertEquals(3, sim.modelApi)
  }

  // ===============================================================================================
  // T06-T10: Controller Spec, Nintendo Pro vs Xbox Mapping, 4 Modes & 14 Guides
  // ===============================================================================================

  @Test
  fun controllerSpecCatalogHasAll18Controls4Modes14GuidesAndCorrectNintendoXboxMapping() {
    assertEquals(18, ControllerSpecCatalog.controls.size)
    assertEquals(4, ControllerSpecCatalog.modes.size)
    assertEquals(14, ControllerSpecCatalog.guides.size)

    // Nintendo Pro swaps physical A/B and X/Y compared to Xbox logical padd names
    val south = ControllerSpecCatalog.controlByLogicalKey("a")!!
    assertEquals("sit_toggle", south.defaultSkill)
    assertEquals("B (unten)", south.labelFor(ControllerLayoutMode.NINTENDO_PRO))
    assertEquals("A (unten)", south.labelFor(ControllerLayoutMode.XBOX))

    val east = ControllerSpecCatalog.controlByLogicalKey("b")!!
    assertEquals("ground_pick", east.defaultSkill)
    assertEquals("A (rechts)", east.labelFor(ControllerLayoutMode.NINTENDO_PRO))
    assertEquals("B (rechts)", east.labelFor(ControllerLayoutMode.XBOX))

    val home = ControllerSpecCatalog.controlByLogicalKey("home")!!
    assertEquals("flashlight_toggle", home.defaultSkill)
    assertFalse(home.bindable)
    assertTrue(home.safetyProtected)

    assertTrue(ControllerSpecCatalog.guides.any { it.id == "pick_up_object" })
    assertTrue(ControllerSpecCatalog.guides.any { it.id == "open_beak" })
    assertTrue(ControllerSpecCatalog.searchGuides("Schnabel").isNotEmpty())
  }

  // ===============================================================================================
  // T11-T14: Settings Schema, Read-Back Verification, Conflict Detection, Reset, robotctl
  // ===============================================================================================

  @Test
  fun settingsRepositoryHandlesRpcReadBackConflictsSafetyGateResetAndRobotctl() = runTest {
    assertEquals(8, RobotSettingsCatalog.sections.size)
    assertTrue(RobotSettingsCatalog.allDefinitions.size >= 26)
    assertNotNull(RobotSettingsCatalog.byKey("follow.memory_ms"))
    assertNotNull(RobotSettingsCatalog.byKey("media.quality"))
    assertNotNull(RobotSettingsCatalog.byKey("policy.allow_community"))

    val repo = RobotSettingsRepository(InMemoryKeyValueStore())
    var robotVolume = 80
    val rpc = FakeRobotRpc(isConnected = true) { method, params ->
      when (method) {
        "robot.setVolume" -> {
          robotVolume = params!!.getInt("volume")
          Result.success(JSONObject().put("ok", true))
        }
        "robot.volume" -> Result.success(JSONObject().put("volume", robotVolume))
        "robot.autonomous" -> Result.success(JSONObject().put("ok", true))
        else -> Result.success(JSONObject())
      }
    }

    // RPC write + read-back confirmation
    val volConfirmed = repo.applySetting("duck1", "robot.volume", "65", rpc)
    assertEquals(SettingSaveState.CONFIRMED, volConfirmed.saveState)
    assertEquals("65", volConfirmed.value)

    // Safety-confirmed setting must fail without confirmation
    val autoBlocked = repo.applySetting("duck1", "robot.autonomous", "true", rpc, safetyConfirmed = false)
    assertEquals(SettingSaveState.FAILED, autoBlocked.saveState)
    assertEquals("false", repo.getValue("duck1", "robot.autonomous"))

    val autoOk = repo.applySetting("duck1", "robot.autonomous", "true", rpc, safetyConfirmed = true)
    assertEquals(SettingSaveState.CONFIRMED, autoOk.saveState)

    // External conflict detection + accept + reset
    val conflict = repo.detectExternalConflict("duck1", "robot.volume", "40")!!
    assertEquals(SettingSaveState.CONFLICT, conflict.saveState)
    assertEquals("40", conflict.externalValue)

    val accepted = repo.acceptExternalValue("duck1", "robot.volume")!!
    assertEquals(SettingSaveState.CONFIRMED, accepted.saveState)
    assertEquals("40", accepted.value)

    val reset = repo.resetSetting("duck1", "robot.volume")!!
    assertEquals("80", reset.value)
    assertEquals(SettingSaveState.IDLE, reset.saveState)

    // Safe robotctl command generation (including restart hint for mediad)
    val mediaCmd = repo.buildRobotctlCommand("media.quality", "1080p30")
    assertTrue(mediaCmd.contains("sudo robotctl configure media.quality 1080p30"))
    assertTrue(mediaCmd.contains("systemctl restart mediad"))

    // Reject shell injection in value
    val injectionFailed = runCatching {
      repo.buildRobotctlCommand("media.quality", "720p30; rm -rf /")
    }.isFailure
    assertTrue(injectionFailed)
  }

  // ===============================================================================================
  // T15-T18 & T45: SmoothFaceGazeController (Deadzone, Velocity Cap, Multi-Face Lock, Loss, Preempt)
  // ===============================================================================================

  @Test
  fun smoothFaceGazeControllerEnforcesDeadzoneSpeedLimitHysteresisReturnAndManualPreemption() {
    val arbiter = ControlPriorityArbiter(manualPreemptHoldMs = 2_500L)
    val cfg = FaceGazeConfig(
      deadzone = 0.06f,
      smoothingAlpha = 0.35f,
      maxAngularVelRadS = 0.65f,
      maxAccelRadS2 = 1.8f,
      lossTimeoutMs = 2_000L,
      neutralPitch = -0.34f,
      neutralYaw = 0f,
    )
    val controller = SmoothFaceGazeController(cfg, arbiter)

    // 1. Deadzone: centered face produces zero micro-jitter commands
    val deadStep = controller.update(listOf(FaceBoxHint(0.51f, 0.49f, 0.22f)), dtSeconds = 0.05f, nowMs = 1_000L)
    assertFalse(deadStep.shouldSendCommand)
    assertTrue(deadStep.targetLocked)
    assertTrue(deadStep.inDeadzonePause)

    // 2. Off-center face: moves smoothly toward left (positive yaw) within max angular velocity
    var prevYaw = controller.currentPose().headYaw
    var t = 1_100L
    val faceLeft = FaceBoxHint(centerX = 0.15f, centerY = 0.40f, widthRatio = 0.20f)
    for (i in 0 until 15) {
      val step = controller.update(listOf(faceLeft), dtSeconds = 0.05f, nowMs = t)
      val deltaYaw = abs(step.pose.headYaw - prevYaw)
      assertTrue("Velocity cap exceeded: $deltaYaw", deltaYaw <= cfg.maxAngularVelRadS * 0.05f + 1e-4f)
      prevYaw = step.pose.headYaw
      t += 50L
    }
    assertTrue("Head should have turned left (+yaw)", controller.currentPose().headYaw > 0.10f)

    // 3. Multi-person hysteresis: keeps lock on person near 0.18 rather than jumping to larger person at 0.85
    val multiStep = controller.update(
      listOf(
        FaceBoxHint(centerX = 0.18f, centerY = 0.41f, widthRatio = 0.18f),
        FaceBoxHint(centerX = 0.85f, centerY = 0.50f, widthRatio = 0.35f),
      ),
      dtSeconds = 0.05f,
      nowMs = t,
    )
    assertEquals(0.18f, multiStep.selectedFace!!.centerX, 1e-3f)

    // 4. Manual preemption immediately blocks gaze commands (T18)
    arbiter.claim(ControlPriority.MANUAL_USER, nowMs = t + 100L)
    val poseBeforeManual = controller.currentPose()
    val preemptedStep = controller.update(listOf(faceLeft), dtSeconds = 0.05f, nowMs = t + 150L)
    assertTrue(preemptedStep.preemptedByManual)
    assertFalse(preemptedStep.shouldSendCommand)
    assertEquals(poseBeforeManual, preemptedStep.pose)
    arbiter.release(ControlPriority.MANUAL_USER)

    // 5. After manual hold + lossTimeoutMs without face, smoothly returns toward neutral
    val afterLossStart = t + 3_000L
    val lossStep1 = controller.update(emptyList(), dtSeconds = 0.05f, nowMs = afterLossStart)
    assertTrue(lossStep1.isReturningToNeutral)
    assertTrue(lossStep1.shouldSendCommand)

    var rt = afterLossStart + 50L
    repeat(80) {
      controller.update(emptyList(), dtSeconds = 0.05f, nowMs = rt)
      rt += 50L
    }
    assertEquals(cfg.neutralYaw, controller.currentPose().headYaw, 0.01f)
    assertEquals(cfg.neutralPitch, controller.currentPose().headPitch, 0.01f)
  }

  @Test
  fun nativeFollowTelemetryParserExtractsFollowBlockFromRobotState() {
    val state = JSONObject().put(
      "follow",
      JSONObject()
        .put("camera", "front")
        .put("target", "person")
        .put("target_m", 1.25)
        .put("stop_m", 0.30)
        .put("clipped", true)
        .put("age_ms", 120)
        .put("seen", true),
    )
    val parsed = NativeFollowTelemetryParser.parse(state)!!
    assertEquals("front", parsed.camera)
    assertEquals("person", parsed.target)
    assertEquals(1.25f, parsed.targetM!!, 1e-3f)
    assertEquals(0.30f, parsed.stopM!!, 1e-3f)
    assertTrue(parsed.clipped)
    assertEquals(120L, parsed.ageMs)
    assertTrue(parsed.seen)
    assertEquals(1, parsed.personCount)
  }

  // ===============================================================================================
  // T21-T27 & T33-T35: Skill Security Validator & All 4 Reference Candidates
  // ===============================================================================================

  @Test
  fun securityValidatorHandlesAllFourReferenceCandidatesAndBlocksDangerousFiles() {
    // 1. fffiloni/microduck-polite-bow-b1d864 (no manifest.json + forbidden checkpoint .pt)
    val bowFiles = listOf("policy.onnx", "preview_metrics.json", "checkpoints/model_final.pt", "media/preview.mp4")
    val (_, bowForbidden) = SkillSecurityValidator.classifyRepoFiles(bowFiles)
    assertEquals(listOf("checkpoints/model_final.pt"), bowForbidden)

    val bowFallback = PolicyManifestParser.parseFallbackFromRepoMetadata(
      repoId = "fffiloni/microduck-polite-bow-b1d864",
      previewMetricsJson = """{"obs_dim":61,"action_dim":14,"entry_pose":"standing"}""",
      repoFiles = bowFiles,
    )!!
    assertTrue(bowFallback.fromFallback)
    assertEquals("media/preview.mp4", bowFallback.previewPath)
    val (bowCompat, _) = SkillSecurityValidator.validateManifestCompatibility(
      manifest = bowFallback,
      origin = SkillOrigin.COMMUNITY,
      robotModelApi = 3,
      communityAllowed = true,
      repoFiles = bowFiles,
    )
    assertEquals(SkillCompatStatus.UNVERIFIED_NO_MANIFEST, bowCompat)

    // 2. RemiFabre/microduck-flamingo-cycle (perpetual + forbidden control.py)
    val flamingoFiles = listOf("manifest.json", "policy.onnx", "control.py", "preview.mp4")
    val (_, flamingoForbidden) = SkillSecurityValidator.classifyRepoFiles(flamingoFiles)
    assertEquals(listOf("control.py"), flamingoForbidden)
    val flamingoManifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "flamingo-cycle",
        "robot": {"model": "microduck", "model_api": 1},
        "io": {"obs_dim": 61, "action_dim": 14},
        "entry_pose": "standing",
        "kind": "perpetual",
        "command": {"encoding": "constant", "default": [1, 1, 0], "unwind": [0, 1, 0]},
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
      flamingoFiles,
    )!!
    val (flamingoBlockedOptIn, _) = SkillSecurityValidator.validateManifestCompatibility(
      flamingoManifest, SkillOrigin.COMMUNITY, robotModelApi = 2, communityAllowed = false, repoFiles = flamingoFiles
    )
    assertEquals(SkillCompatStatus.NEEDS_COMMUNITY_OPT_IN, flamingoBlockedOptIn)
    val (flamingoOk, _) = SkillSecurityValidator.validateManifestCompatibility(
      flamingoManifest, SkillOrigin.COMMUNITY, robotModelApi = 2, communityAllowed = true, repoFiles = flamingoFiles
    )
    assertEquals(SkillCompatStatus.COMPATIBLE, flamingoOk)

    // 3. HannesVonEssen/microduck-backwards-scoot (entry_pose=seated, tested_on_hardware=true)
    val scootFiles = listOf("manifest.json", "policy.onnx", "checkpoint.pt")
    val (_, scootForbidden) = SkillSecurityValidator.classifyRepoFiles(scootFiles)
    assertEquals(listOf("checkpoint.pt"), scootForbidden)
    val scootManifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "backwards-scoot",
        "robot": {"model": "microduck", "model_api": 1},
        "io": {"obs_dim": 61, "action_dim": 14},
        "entry_pose": "seated",
        "kind": "perpetual",
        "tested_on_hardware": true,
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
      scootFiles,
    )!!
    val scootItem = SkillCatalogItem(
      repoId = "HannesVonEssen/microduck-backwards-scoot",
      name = "backwards-scoot",
      author = "HannesVonEssen",
      descriptionDe = "Rückwärts rutschen im Sitzen",
      category = "Sitz-Tricks",
      sha = "abc123",
      downloads = null,
      likes = null,
      lastModified = null,
      license = null,
      previewUrl = null,
      onnxFilename = "policy.onnx",
      onnxSizeBytes = 1024L,
      onnxSha256 = null,
      manifest = scootManifest,
      origin = SkillOrigin.COMMUNITY,
      compatStatus = SkillCompatStatus.COMPATIBLE,
      compatReasonDe = "OK",
      hwVerification = HardwareVerification.TESTED_ON_HARDWARE,
      hasForbiddenFiles = true,
      forbiddenFiles = scootForbidden,
    )
    assertEquals("Nicht angegeben", scootItem.downloadsLabel())
    // Blocked while standing!
    val scootStanding = SkillSecurityValidator.validateExecutionPreconditions(
      scootItem, connected = true, posture = Posture.STANDING, mode = "walk", busy = false, movementAllowed = true, holdSeconds = 2.0
    )
    assertFalse(scootStanding.ok)
    // Allowed while sitting with explicit holdSeconds!
    val scootSeated = SkillSecurityValidator.validateExecutionPreconditions(
      scootItem, connected = true, posture = Posture.SITTING, mode = "walk", busy = false, movementAllowed = true, holdSeconds = 2.0
    )
    assertTrue(scootSeated.ok)

    // 4. pollen-robotics/microduck-object-grasp-v2 (65->15, API 3, mouth=policy, strict aim range)
    val graspManifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "object-grasp-v2",
        "robot": {"model": "microduck", "model_api": 3, "layout": "mouth-v1"},
        "io": {"obs_dim": 65, "action_dim": 15},
        "entry_pose": "standing",
        "kind": "episodic",
        "mouth": "policy",
        "command": {
          "encoding": "constant",
          "default": [0.10, 0.0, 0.0],
          "min": [0.05, -0.05, 0.0],
          "max": [0.15, 0.05, 0.0]
        },
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
      listOf("manifest.json", "policy.onnx"),
    )!!
    // Needs firmware update on API 2
    val (graspApi2, _) = SkillSecurityValidator.validateManifestCompatibility(
      graspManifest, SkillOrigin.OFFICIAL, robotModelApi = 2, communityAllowed = false
    )
    assertEquals(SkillCompatStatus.NEEDS_FIRMWARE_UPDATE, graspApi2)
    // Compatible on API 3 even without community opt-in because official pollen-robotics
    val (graspApi3, _) = SkillSecurityValidator.validateManifestCompatibility(
      graspManifest, SkillOrigin.OFFICIAL, robotModelApi = 3, communityAllowed = false
    )
    assertEquals(SkillCompatStatus.COMPATIBLE, graspApi3)

    // Strict range rejection (NEVER silently clamp!)
    val aimOutOfRange = SkillSecurityValidator.validateAimCommand(
      command = listOf(0.25, 0.0, 0.0),
      min = graspManifest.commandMin!!,
      max = graspManifest.commandMax!!,
    )
    assertFalse(aimOutOfRange.ok)
    assertTrue(aimOutOfRange.primaryMessageDe.contains("X"))
    assertTrue(aimOutOfRange.primaryMessageDe.contains("0.25"))

    val aimValid = SkillSecurityValidator.validateAimCommand(
      command = listOf(0.10, 0.02, 0.0),
      min = graspManifest.commandMin,
      max = graspManifest.commandMax,
    )
    assertTrue(aimValid.ok)

    // mouth=policy with 14 actions MUST be rejected as INCOMPATIBLE
    val badMouthManifest = graspManifest.copy(obsDim = 61, actionDim = 14, mouth = "policy")
    val (badMouthCompat, _) = SkillSecurityValidator.validateManifestCompatibility(
      badMouthManifest, SkillOrigin.OFFICIAL, robotModelApi = 3, communityAllowed = true
    )
    assertEquals(SkillCompatStatus.INCOMPATIBLE, badMouthCompat)
  }

  @Test
  fun huggingFaceCatalogParsesWithoutFabricatingStatsAndSupportsFilterSortAndCache() {
    val store = InMemoryKeyValueStore()
    val catalog = HuggingFaceSkillCatalog(store)
    val rawJson = """
      [
        {
          "id": "pollen-robotics/microduck-object-grasp-v2",
          "author": "pollen-robotics",
          "sha": "1111aaaa",
          "downloads": 120,
          "likes": 18,
          "lastModified": "2026-03-10T10:00:00Z",
          "tags": ["license:apache-2.0"],
          "siblings": [
            {"rfilename": "manifest.json"},
            {"rfilename": "policy.onnx", "size": 1500000},
            {"rfilename": "media/preview.mp4"}
          ]
        },
        {
          "id": "community-dev/microduck-wave",
          "author": "community-dev",
          "sha": "2222bbbb",
          "lastModified": "2026-03-12T10:00:00Z",
          "siblings": [
            {"rfilename": "policy.onnx", "size": 900000},
            {"rfilename": "preview.gif"}
          ]
        }
      ]
    """.trimIndent()

    val parsed = catalog.parseSearchResponse(rawJson, robotModelApi = 3, communityAllowed = true)
    assertEquals(2, parsed.size)

    val official = parsed.first { it.repoId == "pollen-robotics/microduck-object-grasp-v2" }
    assertEquals(SkillOrigin.OFFICIAL, official.origin)
    assertEquals(120, official.downloads)
    assertEquals("apache-2.0", official.license)
    assertTrue(official.previewUrl!!.endsWith("media/preview.mp4"))

    val community = parsed.first { it.repoId == "community-dev/microduck-wave" }
    assertEquals(SkillOrigin.COMMUNITY, community.origin)
    assertNull(community.downloads)
    assertNull(community.likes)
    assertEquals("Nicht angegeben", community.downloadsLabel())
    assertEquals("Nicht angegeben", community.licenseLabel())
    assertTrue(community.previewUrl!!.endsWith("preview.gif"))

    val onlyOfficial = catalog.filterAndSort(parsed, onlyOfficial = true)
    assertEquals(1, onlyOfficial.size)
    val sortedRecent = catalog.filterAndSort(parsed, sortBy = SkillSortOrder.RECENT)
    assertEquals("community-dev/microduck-wave", sortedRecent.first().repoId)
  }

  @Test
  fun executeSkillSendsOnceWithoutAutoRetryOnDisconnect() = runTest {
    val store = SkillRegistryStore(InMemoryKeyValueStore())
    val arbiter = ControlPriorityArbiter()
    val manifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "wave",
        "robot": {"model": "microduck", "model_api": 1},
        "io": {"obs_dim": 61, "action_dim": 14},
        "entry_pose": "standing",
        "kind": "episodic",
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
    )!!
    val item = SkillCatalogItem(
      repoId = "pollen-robotics/microduck-wave",
      name = "wave",
      author = "pollen-robotics",
      descriptionDe = "Winken",
      category = "Begrüßung",
      sha = "abc",
      downloads = 10,
      likes = 2,
      lastModified = null,
      license = "apache-2.0",
      previewUrl = null,
      onnxFilename = "policy.onnx",
      onnxSizeBytes = 1024L,
      onnxSha256 = null,
      manifest = manifest,
      origin = SkillOrigin.OFFICIAL,
      compatStatus = SkillCompatStatus.COMPATIBLE,
      compatReasonDe = "OK",
      hwVerification = HardwareVerification.TESTED_ON_HARDWARE,
      hasForbiddenFiles = false,
    )

    val flakyRpc = FakeRobotRpc(isConnected = true) { _, _ ->
      Result.failure(IOException("link dropped"))
    }
    val res = store.executeSkill(
      duckId = "duck1",
      item = item,
      rpc = flakyRpc,
      posture = Posture.STANDING,
      mode = "walk",
      busy = false,
      movementAllowed = true,
      arbiter = arbiter,
    )
    assertTrue(res.isFailure)
    // Must send robot.do exactly ONCE — never auto-retry!
    assertEquals(1, flakyRpc.recordedCalls.count { it.first == "robot.do" })
  }

  @Test
  fun securityValidatorRejectsPathTraversalOversizedOnnxAndForbiddenTypes() {
    assertFalse(SkillSecurityValidator.isValidRepoId("../evil/repo"))
    assertFalse(SkillSecurityValidator.isSafeFilename("../secret.onnx"))
    assertFalse(SkillSecurityValidator.isSafeFilename("sub/file.onnx"))
    assertFalse(SkillSecurityValidator.isSafeRepoRelativePath("models/../../etc/passwd"))
    assertFalse(SkillSecurityValidator.isSafeRepoRelativePath("/abs/path.onnx"))
    assertTrue(SkillSecurityValidator.isForbiddenFile("payload.py"))
    assertTrue(SkillSecurityValidator.isForbiddenFile("weights.pt"))
    assertTrue(SkillSecurityValidator.isForbiddenFile("run.exe"))
    assertTrue(SkillSecurityValidator.isForbiddenFile("native.so"))

    // >25 MiB rejected
    assertFalse(SkillSecurityValidator.validateFileSize(SkillSecurityValidator.MAX_ONNX_BYTES + 1L, isOnnx = true).ok)
    assertTrue(SkillSecurityValidator.validateFileSize(1_048_576L, isOnnx = true).ok)

    // SHA-256 verification
    val sampleBytes = byteArrayOf(1, 2, 3, 4)
    val expectedSha = SkillSecurityValidator.computeSha256Hex(sampleBytes)
    assertTrue(SkillSecurityValidator.verifySha256(sampleBytes, expectedSha).ok)
    assertFalse(SkillSecurityValidator.verifySha256(sampleBytes, "00".repeat(32)).ok)

    // ONNX inspector integration (dead/constant smoke failure rejected)
    val fakeDeadInspector = object : OnnxPolicyInspector {
      override fun inspect(bytes: ByteArray, expectedModelApi: Int?) =
        OnnxInspectionReport(false, obsDim = 61, actionDim = 14, smokeMaxDiff = 0.0, errorDe = "Smoke-Test fehlgeschlagen")
    }
    val report = SkillSecurityValidator.validateOnnxPolicyBytes(sampleBytes, expectedModelApi = 3, inspector = fakeDeadInspector)
    assertFalse(report.ok)
  }

  @Test
  fun installFromHubRuns12StepsAndNeverAutoExecutesSkill() = runTest {
    val store = SkillRegistryStore(InMemoryKeyValueStore())
    val manifest = PolicyManifestParser.parseManifestJson(
      """
      {
        "schema_version": 2,
        "name": "object-grasp-v2",
        "robot": {"model": "microduck", "model_api": 3},
        "io": {"obs_dim": 65, "action_dim": 15},
        "entry_pose": "standing",
        "kind": "episodic",
        "mouth": "policy",
        "onnx": "policy.onnx"
      }
      """.trimIndent(),
      listOf("manifest.json", "policy.onnx"),
    )!!
    val item = SkillCatalogItem(
      repoId = "pollen-robotics/microduck-object-grasp-v2",
      name = "object-grasp-v2",
      author = "pollen-robotics",
      descriptionDe = "Objekt greifen",
      category = "Greifen",
      sha = "deadbeef",
      downloads = 42,
      likes = 7,
      lastModified = "2026-03-01T12:00:00Z",
      license = "apache-2.0",
      previewUrl = null,
      onnxFilename = "policy.onnx",
      onnxSizeBytes = 2_000_000L,
      onnxSha256 = null,
      manifest = manifest,
      origin = SkillOrigin.OFFICIAL,
      compatStatus = SkillCompatStatus.COMPATIBLE,
      compatReasonDe = "OK",
      hwVerification = HardwareVerification.TESTED_ON_HARDWARE,
      hasForbiddenFiles = false,
    )

    val rpc = FakeRobotRpc(isConnected = true) { method, _ ->
      when (method) {
        "policy.fetch" -> Result.success(JSONObject().put("ok", true))
        "robot.setSkill" -> Result.success(JSONObject().put("ok", true))
        "robot.skills" -> Result.success(JSONObject().put("installed", JSONArray(listOf("object-grasp-v2"))))
        else -> Result.success(JSONObject())
      }
    }

    val stepsSeen = mutableListOf<Int>()
    val res = store.installFromHub(
      duckId = "duck1",
      item = item,
      rpc = rpc,
      robotModelApi = 3,
      communityAllowed = false,
      onProgress = { stepsSeen.add(it.step) },
    )
    assertTrue(res.isSuccess)
    assertEquals((1..12).toList(), stepsSeen)
    // CRITICAL SAFETY INVARIANT: robot.do must NEVER be invoked during installation!
    assertFalse(rpc.recordedCalls.any { it.first == "robot.do" })
    assertEquals(1, store.listInstalled("duck1").size)
  }

  // ===============================================================================================
  // T28-T32: ControllerConfigManager, Safety Button Protection & Transactional Profile Rollback
  // ===============================================================================================

  @Test
  fun controllerConfigManagerProtectsSafetyButtonsAndRollsBackOnErrorOrMismatch() = runTest {
    val mgr = ControllerConfigManager(InMemoryKeyValueStore())
    val liveBindings = linkedMapOf(
      "a" to "sit_toggle",
      "b" to "ground_pick",
      "x" to "",
      "y" to "excited",
      "lb" to "yes",
      "rb" to "no",
    )

    val normalRpc = FakeRobotRpc(isConnected = true) { method, params ->
      when (method) {
        "pad.bindings" -> Result.success(JSONObject().put("bindings", JSONObject(liveBindings as Map<*, *>)))
        "pad.bind" -> {
          liveBindings[params!!.getString("button")] = params.getString("skill")
          Result.success(JSONObject().put("ok", true))
        }
        else -> Result.success(JSONObject())
      }
    }

    // Safety-protected buttons MUST be rejected
    for (protectedKey in listOf("start", "select", "lt", "rt", "dpad_left", "home")) {
      assertFalse(mgr.isBindableButton(protectedKey))
      assertTrue(mgr.bindButton(normalRpc, protectedKey, "excited").isFailure)
    }

    // Built-in profiles cannot be deleted
    assertEquals(4, ControllerConfigManager.BUILT_IN_PROFILES.size)
    assertFalse(mgr.deleteProfile("duck1", "builtin_standard"))

    // Custom profile CRUD
    val custom = mgr.createProfile(
      "duck1",
      "TestProfil",
      mapOf("a" to "sit_toggle", "b" to "ground_pick", "x" to "excited", "y" to "yes", "lb" to "no", "rb" to "excited"),
    ).getOrThrow()
    val renamed = mgr.renameProfile("duck1", custom.id, "TestProfil 2").getOrThrow()
    assertEquals("TestProfil 2", renamed.name)

    // Rollback test: fail on writing "rb" -> previous bindings MUST be restored!
    val snapshotBefore = liveBindings.toMap()
    val failingRpc = FakeRobotRpc(isConnected = true) { method, params ->
      when (method) {
        "pad.bindings" -> Result.success(JSONObject().put("bindings", JSONObject(liveBindings as Map<*, *>)))
        "pad.bind" -> {
          val btn = params!!.getString("button")
          val skill = params.getString("skill")
          if (btn == "rb" && skill == "excited") {
            Result.failure(IOException("simulated write error on rb"))
          } else {
            liveBindings[btn] = skill
            Result.success(JSONObject().put("ok", true))
          }
        }
        else -> Result.success(JSONObject())
      }
    }

    val applyRes = mgr.applyProfile(
      duckId = "duck1",
      profileId = renamed.id,
      rpc = failingRpc,
      availableSkills = setOf("sit_toggle", "ground_pick", "excited", "yes", "no"),
    )
    assertFalse(applyRes.ok)
    assertTrue(applyRes.rolledBack)
    assertEquals(snapshotBefore, liveBindings)

    // Missing skill detection in readBindings + resetAllButtons
    liveBindings["x"] = "deleted_community_skill"
    val readWithMissing = mgr.readBindings(
      normalRpc,
      availableSkills = setOf("sit_toggle", "ground_pick", "excited", "yes", "no"),
    ).getOrThrow()
    assertTrue(readWithMissing.first { it.button == "x" }.missingSkill)

    val resetAll = mgr.resetAllButtons(normalRpc)
    assertTrue(resetAll.isSuccess)
    assertEquals("", liveBindings["x"])
    assertEquals("ground_pick", liveBindings["b"])
  }

  // ===============================================================================================
  // T36: VisualSequenceEditorStore Limits & Validation
  // ===============================================================================================

  @Test
  fun visualSequenceEditorEnforcesStepRepeatDurationAndActionLimits() {
    val store = VisualSequenceEditorStore(InMemoryKeyValueStore())

    // Default Professor template is valid
    val prof = VisualSequenceEditorStore.defaultProfessorTemplate()
    assertTrue(store.validate(prof).ok)
    assertTrue(prof.requiresAppConnection)

    // > 12 steps rejected
    val tooManySteps = CustomTrickSequence(
      id = "s1",
      name = "Zu lang",
      steps = List(13) { SequenceStep("nod", "Nicken", 200) },
      repeatCount = 1,
    )
    assertFalse(store.validate(tooManySteps).ok)

    // > 3 repeats rejected
    val tooManyRepeats = CustomTrickSequence(
      id = "s2",
      name = "Zu oft",
      steps = listOf(SequenceStep("nod", "Nicken", 500)),
      repeatCount = 4,
    )
    assertFalse(store.validate(tooManyRepeats).ok)

    // > 20s total duration (including repeats) rejected
    val tooLongTotal = CustomTrickSequence(
      id = "s3",
      name = "Zu lange Dauer",
      steps = listOf(SequenceStep("pause", "Pause", 8_000)),
      repeatCount = 3,
    )
    assertFalse(store.validate(tooLongTotal).ok)

    // Disallowed action rejected
    val badAction = CustomTrickSequence(
      id = "s4",
      name = "Verbotene Aktion",
      steps = listOf(SequenceStep("robot.shutdown", "Aus", 500)),
      repeatCount = 1,
    )
    assertFalse(store.validate(badAction).ok)
  }
}
