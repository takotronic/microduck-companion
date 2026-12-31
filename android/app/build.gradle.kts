import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val localProps = Properties().apply {
  val localFile = rootProject.file("local.properties")
  if (localFile.isFile) {
    localFile.inputStream().use { load(it) }
  }
}

fun resolveEditionProp(key: String, defaultValue: String): String =
  (project.findProperty(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() })
    ?: (localProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() })
    ?: defaultValue

val resolvedApplicationId = resolveEditionProp("microduck.applicationId", "org.microduck.companion")
val resolvedDefaultWalkMode = resolveEditionProp("microduck.defaultWalkMode", "false").equals("true", ignoreCase = true)
val enableAbiSplits = resolveEditionProp("microduck.abiSplits", "false").equals("true", ignoreCase = true)

val audioBridgeCandidates = listOf(
  layout.projectDirectory.file("../../duck-audio-bridge-rs/target/aarch64-unknown-linux-musl/release/duck-audio-bridge").asFile,
  layout.projectDirectory.file("../../duck-audio-bridge-rs/duck-audio-bridge-aarch64").asFile,
)
val audioBridgeAssetFile = layout.projectDirectory.file("src/main/assets/duck-audio-bridge-aarch64").asFile
val sharedI18nSourceDir = layout.projectDirectory.dir("../../shared/i18n").asFile
val sharedI18nTargetDir = layout.projectDirectory.dir("src/main/assets/i18n").asFile

fun computeFileSha256Hex(file: File): String {
  val md = MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
    val buf = ByteArray(8192)
    while (true) {
      val n = input.read(buf)
      if (n <= 0) break
      md.update(buf, 0, n)
    }
  }
  return md.digest().joinToString("") { "%02x".format(it) }
}

val resolvedAudioBridgeSource = audioBridgeCandidates.firstOrNull { it.isFile && it.length() > 0L }
val audioBridgeSha256 = when {
  resolvedAudioBridgeSource != null -> computeFileSha256Hex(resolvedAudioBridgeSource)
  audioBridgeAssetFile.isFile && audioBridgeAssetFile.length() > 0L -> computeFileSha256Hex(audioBridgeAssetFile)
  else -> ""
}

android {
  namespace = "org.microduck.companion"
  compileSdk = 36
  defaultConfig {
    applicationId = resolvedApplicationId
    minSdk = 29
    targetSdk = 36
    versionCode = 27
    versionName = "4.2.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("String", "BUILD_TAG", "\"microduck-4.2.0-arm64-x86\"")
    buildConfigField("Boolean", "DEFAULT_WALK_MODE", resolvedDefaultWalkMode.toString())
    buildConfigField("String", "AUDIO_BRIDGE_SHA256", "\"$audioBridgeSha256\"")
  }

  flavorDimensions += "env"
  productFlavors {
    create("prod") {
      dimension = "env"
    }
    create("uitest") {
      dimension = "env"
      applicationIdSuffix = ".uitest"
      versionNameSuffix = "-uitest"
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  splits {
    abi {
      isEnable = enableAbiSplits
      reset()
      include("arm64-v8a", "x86_64")
      isUniversalApk = true
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += listOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
      )
    }
  }
}

kotlin {
  jvmToolchain(21)
}

abstract class CopyAudioBridgeAssetTask : DefaultTask() {
  @get:Internal
  abstract val candidatePaths: ListProperty<String>

  @get:Internal
  abstract val targetAssetFile: RegularFileProperty

  @TaskAction
  fun copyIfPresent() {
    val src = candidatePaths.get()
      .map { path -> File(path) }
      .firstOrNull { f -> f.isFile && f.length() > 0L }
    val dst = targetAssetFile.get().asFile
    if (src != null) {
      dst.parentFile?.mkdirs()
      src.copyTo(dst, overwrite = true)
      logger.lifecycle("copyAudioBridgeAsset: bundled ${src.name} (${dst.length()} bytes)")
    } else {
      logger.lifecycle("copyAudioBridgeAsset: no local duck-audio-bridge binary found; skipping gracefully.")
    }
  }
}

abstract class CopySharedI18nAssetsTask : DefaultTask() {
  @get:Internal
  abstract val sourceDirPath: Property<String>

  @get:Internal
  abstract val targetDirPath: Property<String>

  @TaskAction
  fun copyIfPresent() {
    val srcDir = File(sourceDirPath.get())
    val dstDir = File(targetDirPath.get())
    if (!srcDir.isDirectory) {
      logger.lifecycle("copySharedI18nAssets: no shared/i18n directory found; skipping gracefully.")
      return
    }
    val jsonFiles = srcDir.listFiles { f -> f.isFile && f.name.endsWith(".json", ignoreCase = true) }
      ?.sortedBy { it.name }
      ?: emptyList()
    if (jsonFiles.isEmpty()) {
      logger.lifecycle("copySharedI18nAssets: no *.json files in shared/i18n; skipping.")
      return
    }
    dstDir.mkdirs()
    for (file in jsonFiles) {
      file.copyTo(File(dstDir, file.name), overwrite = true)
    }
    logger.lifecycle("copySharedI18nAssets: bundled ${jsonFiles.size} i18n JSON file(s) into assets/i18n/.")
  }
}

val copyAudioBridgeAsset by tasks.registering(CopyAudioBridgeAssetTask::class) {
  group = "build"
  description = "Copies locally built aarch64 duck-audio-bridge binary into app assets when present (skips gracefully in CI)."
  candidatePaths.set(audioBridgeCandidates.map { it.absolutePath })
  targetAssetFile.set(audioBridgeAssetFile)
}

val copySharedI18nAssets by tasks.registering(CopySharedI18nAssetsTask::class) {
  group = "build"
  description = "Copies shared/i18n/*.json translation bundles into app assets/i18n/ when present."
  sourceDirPath.set(sharedI18nSourceDir.absolutePath)
  targetDirPath.set(sharedI18nTargetDir.absolutePath)
}

tasks.named("preBuild") {
  dependsOn(copyAudioBridgeAsset, copySharedI18nAssets)
}

tasks.configureEach {
  if (name.startsWith("merge") && name.endsWith("Assets")) {
    dependsOn(copyAudioBridgeAsset, copySharedI18nAssets)
  }
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  // Core Android dependencies
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)

  // Arch Components
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  // Compose
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  // Tooling
  debugImplementation(libs.androidx.compose.ui.tooling)
  // Instrumented tests
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // Local tests: jUnit, coroutines, real org.json for JVM unit tests
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation("org.json:json:20240303")

  // Instrumented tests: jUnit rules and runners
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)

  // Navigation
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // On-device LiteRT-LM (Gemma 4 E4B/E2B .litertlm on Android NPU / GPU)
  implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")

  // 100% offline bundled ML Kit Face Detection + ONNX Runtime SFace 128-D (16 KB page-aligned)
  implementation("com.google.mlkit:face-detection:16.1.7")
  implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

  // Offline QR Setup-Code scanner (CameraX 1.4.2 + ML Kit Barcode 17.3.0, 16 KB page-aligned)
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.view)
  implementation(libs.mlkit.barcode.scanning)

  // 1-Click SSH Audio-Bridge installer (modern OpenSSH ed25519/curve25519 via JSch + BouncyCastle)
  implementation(libs.jsch)
  implementation(libs.bouncycastle.bcprov)

  // WebSocket client for opted-in Cloud Realtime Audio (Gemini Live 1 & OpenAI Realtime)
  implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
