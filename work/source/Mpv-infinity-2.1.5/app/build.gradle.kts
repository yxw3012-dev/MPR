import com.android.build.api.variant.FilterConfiguration
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties
import java.io.File

val localProperties =
  Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.exists()) {
      localFile.inputStream().use { load(it) }
    }
  }

val prebuiltNativeDir = providers.gradleProperty("prebuiltNativeDir").orNull?.let { path ->
  rootProject.file(path).apply { require(isDirectory) { "prebuiltNativeDir must name an existing directory" } }.absolutePath
}

val targetAbiProp = project.findProperty("targetAbi")?.toString() ?: localProperties.getProperty("targetAbi")
val enableX86 = project.findProperty("enableX86") != "false"
val x86Abis = if (enableX86) listOf("x86", "x86_64") else emptyList()
val activeAbis =
  if (!targetAbiProp.isNullOrBlank()) {
    targetAbiProp.split(",").map { it.trim() }
  } else {
    listOf("arm64-v8a", "armeabi-v7a") + x86Abis
  }
val universalOnlyDistributions = setOf("noVulkan", "fongmi")
val releaseVersionCode = 259
val versionCodeBandSize = 10_000
val stableVersionCode = releaseVersionCode * versionCodeBandSize + (versionCodeBandSize - 1)
val previewVersionCode =
  (releaseVersionCode + 1) * versionCodeBandSize +
    (getCommitCount().toIntOrNull() ?: 1).coerceIn(1, versionCodeBandSize - 2)

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose.compiler)
  alias(libs.plugins.kotlinx.serialization)
  alias(libs.plugins.ksp)
  alias(libs.plugins.room)
  alias(libs.plugins.ktlint)
}

android {
  namespace = "app.infinity.mpvz"
  testBuildType = "privateOptimized"
  compileSdk = 37
  if (prebuiltNativeDir == null) ndkVersion = "27.3.13750724"

  defaultConfig {
    applicationId = "app.infinity.mpvz"
    testInstrumentationRunner = "app.infinity.mpvz.validation.MusicPlaybackValidationRunner"
    minSdk = 26
    targetSdk = 36
    // Stable occupies the top of its version band. Preview uses the next band's commit-count
    // offset, so Stable -> Preview -> newer Preview -> next Stable is always an Android upgrade.
    versionCode = stableVersionCode
    versionName = "2.1.5"
    buildConfigField("boolean", "MEDIA_SPACE_INTEGRATION", "false")

    vectorDrawables {
      useSupportLibrary = true
    }

    buildConfigField("String", "GIT_SHA", "\"${getCommitSha()}\"")
    buildConfigField("int", "GIT_COUNT", getCommitCount())

    if (prebuiltNativeDir == null) {
      externalNativeBuild {
        cmake {
          abiFilters += activeAbis
        }
      }
    }
  }

  if (prebuiltNativeDir == null) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
      }
    }
  } else {
    sourceSets.getByName("main").jniLibs.srcDir("$prebuiltNativeDir/app")
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
  }

  flavorDimensions += "distribution"

  productFlavors {
    create("standard") {
      dimension = "distribution"
      buildConfigField("boolean", "ENABLE_UPDATE_FEATURE", "true")
      buildConfigField("String", "UPDATE_APK_VARIANT", "\"standard\"")
      buildConfigField("boolean", "SCOPED_STORAGE_ONLY", "false")
      buildConfigField("boolean", "MPV_SUPPORTS_VULKAN", "true")
      buildConfigField("boolean", "MPV_SUPPORTS_MEDIACODEC_VULKAN", "false")
    }

    create("noVulkan") {
      dimension = "distribution"
      buildConfigField("boolean", "ENABLE_UPDATE_FEATURE", "true")
      buildConfigField("String", "UPDATE_APK_VARIANT", "\"no-vulkan\"")
      buildConfigField("boolean", "SCOPED_STORAGE_ONLY", "false")
      buildConfigField("boolean", "MPV_SUPPORTS_VULKAN", "false")
      buildConfigField("boolean", "MPV_SUPPORTS_MEDIACODEC_VULKAN", "false")
    }

    create("fongmi") {
      dimension = "distribution"
      buildConfigField("boolean", "ENABLE_UPDATE_FEATURE", "true")
      buildConfigField("String", "UPDATE_APK_VARIANT", "\"fongmi\"")
      buildConfigField("boolean", "SCOPED_STORAGE_ONLY", "false")
      buildConfigField("boolean", "MPV_SUPPORTS_VULKAN", "true")
      buildConfigField("boolean", "MPV_SUPPORTS_MEDIACODEC_VULKAN", "true")
    }
  }

  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }

  splits {
    abi {
      isEnable = true
      reset()
      include(*activeAbis.toTypedArray())
      isUniversalApk = activeAbis.size > 1
    }
  }

  buildTypes {
    create("mediaSpace") {
      initWith(getByName("debug"))
      applicationIdSuffix = ".figmapreview"
      versionNameSuffix = ""
      signingConfig = if (providers.gradleProperty("prototypeUnsigned").orNull == "true") null else signingConfigs.create("mediaSpace") {
        initWith(signingConfigs.getByName("debug"))
        storeFile = providers.gradleProperty("prototypeSigningStoreFile").map { file(it) }
          .getOrElse(File(System.getProperty("user.home"), ".android/debug.keystore"))
      }
      buildConfigField("boolean", "MEDIA_SPACE_INTEGRATION", "true")
      buildConfigField("boolean", "IS_PREVIEW_BUILD", "false")
      buildConfigField("boolean", "ENABLE_UPDATE_FEATURE", "false")
      resValue("string", "app_name", "MPR")
      matchingFallbacks += listOf("debug", "release")
    }
    named("release") {
      buildConfigField("boolean", "IS_PREVIEW_BUILD", "false")
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
      )
      ndk {
        debugSymbolLevel = "none"
      }
    }

    create("privateOptimized") {
      initWith(getByName("release"))
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-private.16.10"
      signingConfig = signingConfigs.getByName("debug")
      isDebuggable = false
      matchingFallbacks += listOf("release")
      resValue("string", "app_name", "Mpv∞")
    }

    create("preview") {
      initWith(getByName("release"))
      signingConfig = null
      buildConfigField("boolean", "IS_PREVIEW_BUILD", "true")
      versionNameSuffix = "-beta.r${getCommitCount()}"
    }

    named("debug") {
      buildConfigField("boolean", "IS_PREVIEW_BUILD", "false")
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-${getCommitCount()}"
      resValue("string", "app_name", "Mpv∞-Debug")
    }
  }

  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    compose = true
    viewBinding = true
    buildConfig = true
    resValues = true
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
      excludes += "META-INF/DEPENDENCIES"
      excludes += "META-INF/LICENSE*"
      excludes += "META-INF/NOTICE*"
      excludes += "META-INF/*.kotlin_module"
      excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }
    jniLibs {
      useLegacyPackaging = true
      pickFirsts += "**/libc++_shared.so"
    }
  }

  @Suppress("UnstableApiUsage")
  androidResources {
    generateLocaleConfig = true
  }

  lint {
    checkReleaseBuilds = false
    abortOnError = false
  }
}

androidComponents {
  val abiCodes =
    mutableMapOf(
      "armeabi-v7a" to 1,
      "arm64-v8a" to 2,
    )
  if (enableX86) {
    abiCodes["x86"] = 3
    abiCodes["x86_64"] = 4
  }

  onVariants { variant ->
    val isUniversalOnly =
      variant.productFlavors.any { (dimension, flavor) ->
        dimension == "distribution" && flavor in universalOnlyDistributions
      }

    variant.outputs.forEach { output ->
      val abi =
        output.filters
          .find { it.filterType == FilterConfiguration.FilterType.ABI }
          ?.identifier

      // Keep universal packages for these flavors, but also publish the arm64-v8a split for
      // modern devices that need the architecture-specific native playback profile.
      if (isUniversalOnly && abi != null && abi != "arm64-v8a") {
        output.enabled.set(false)
      }

      val channelVersionCode =
        if (variant.buildType == "preview") previewVersionCode else (output.versionCode.orNull ?: stableVersionCode)
      output.versionCode.set(if (variant.buildType == "mediaSpace") 26000193 else channelVersionCode * 10 + (abiCodes[abi] ?: 0))
      if (variant.buildType == "mediaSpace") output.versionName.set("1.65-audio-lyrics-original-search")
    }
  }
}

kotlin {
  compilerOptions {
    freeCompilerArgs.addAll(
      "-opt-in=com.google.accompanist.permissions.ExperimentalPermissionsApi",
      "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
      "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
    )
    jvmTarget.set(JvmTarget.JVM_17)
  }
}

composeCompiler {
  includeSourceInformation = false
}

room {
  schemaDirectory("$projectDir/schemas")
}

dependencies {
  add("mediaSpaceImplementation", "org.readium.kotlin-toolkit:readium-navigator:3.2.0")
  add("mediaSpaceImplementation", "org.readium.kotlin-toolkit:readium-streamer:3.2.0")
  add("mediaSpaceImplementation", "io.legere:pdfiumandroid:2.0.3")
  add("mediaSpaceImplementation", project(":mediaspace-ui"))
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.ui)
  implementation(libs.androidx.ui.graphics)
  implementation(libs.androidx.material3.android)
  implementation(libs.google.material)
  implementation(libs.androidx.compose.material)
  implementation(libs.androidx.ui.tooling.preview)
  debugImplementation(libs.androidx.ui.tooling)
  debugImplementation(libs.leakcanary.android)
  testImplementation("junit:junit:4.13.2")
  // JVM tests exercise JSON-backed persistence without the Android runtime.
  testImplementation("org.json:json:20250517")
  implementation(libs.bundles.compose.navigation3)
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.compose.constraintlayout)
  implementation(libs.androidx.preference.ktx)
  implementation(libs.androidx.constraintlayout)
  implementation(libs.composables.material.symbols.rounded.filled.android)
  implementation(libs.composables.material.symbols.rounded.filled.cmp)
  implementation(libs.androidx.compose.animation.graphics)
  implementation(libs.mediasession)
  implementation(libs.androidx.documentfile)
  implementation(libs.androidx.palette)

  implementation(platform(libs.koin.bom))
  implementation(libs.bundles.koin)

  implementation(libs.seeker)
  implementation(libs.compose.prefs)
  implementation(libs.markdown.renderer.m3)

  implementation(libs.accompanist.permissions)

  implementation(libs.room.runtime)
  ksp(libs.room.compiler)
  implementation(libs.room.ktx)

  implementation(libs.kotlinx.immutable.collections)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)
  implementation(files("libs/quickjs-kt-android-1.0.5-nuvio.aar"))
  implementation(libs.retrofit)
  implementation(libs.retrofit.kotlinx.serialization)
  implementation(libs.coil.compose)
  implementation("me.saket.telephoto:zoomable-image-coil3:0.19.0")
  implementation(libs.coil.network.okhttp)
  implementation(libs.androidx.security.crypto)
  implementation(libs.jsoup)
  implementation(libs.androidx.media3.common)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.effect)
  implementation(libs.androidx.media3.transformer)
  implementation("io.github.peerless2012:ass-kt:0.5.1")
  implementation("io.github.peerless2012:ass-media:0.5.1")
  implementation(libs.jellyfin.media3.ffmpeg.decoder)
  implementation(project(":subtitle-libass"))
  implementation(platform(libs.sora.editor.bom))
  implementation(libs.sora.editor)
  implementation(libs.sora.language.textmate)
  // implementation(libs.sora.oniguruma.native)

  coreLibraryDesugaring(libs.desugar.jdk.libs)

  implementation(libs.truetype.parser)
  implementation(libs.fsaf)
  implementation(libs.mediainfo.lib)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.google.cast.framework)

  "standardImplementation"(files("libs/mpvlib.aar"))
  "noVulkanImplementation"(files("libs/mpvlib-no-vulkun.aar"))
  "fongmiImplementation"(files("libs/mpvlib-fongmi.aar"))

  // Network protocol libraries
  implementation(libs.smbj)
  implementation(libs.commons.net)
  implementation(libs.jsch)
  implementation(libs.sardine.android) {
    exclude(group = "xpp3", module = "xpp3")
  }
  implementation(libs.libarchive.android)
  implementation(libs.nanohttpd)
  implementation(libs.lazycolumnscrollbar)
  implementation(libs.reorderable)
  implementation(libs.androidx.biometric)

  // libtorrent4j's Java API plus the native library for every enabled APK ABI.
  implementation(libs.libtorrent4j)
  implementation(libs.libtorrent4j.android.arm64)
  implementation(libs.libtorrent4j.android.arm)
  if (enableX86) {
    implementation(libs.libtorrent4j.android.x86)
    implementation(libs.libtorrent4j.android.x8664)
  }
}

// ---------------- Git helpers ----------------

fun getCommitCount(): String =
  runCommand("git rev-list --count HEAD")?.toLongOrNull()?.takeIf { it >= 0 }?.toString() ?: "0"

fun getCommitSha(): String =
  runCommand("git rev-parse --short HEAD")?.takeIf { it.matches(Regex("[0-9a-fA-F]{7,40}")) } ?: "unknown"

fun runCommand(command: String): String? =
  try {
    val parts = command.split(' ')
    val process =
      ProcessBuilder(parts)
        .directory(rootProject.rootDir)
        .redirectErrorStream(true)
        .start()

    val output =
      process.inputStream
        .bufferedReader()
        .readText()
        .trim()

    if (process.waitFor() == 0) output.ifEmpty { null } else null
  } catch (e: Exception) {
    null
  }













configurations.configureEach {
  if (name.contains("MediaSpace", ignoreCase = true)) {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-android-extensions-runtime")
  }
}

