import java.io.File

plugins { id("com.android.application"); id("org.jetbrains.kotlin.plugin.compose") }
android {
  namespace = "com.mediaspace.prototype"
  compileSdk = 37
  defaultConfig {
    applicationId = "app.infinity.mpvz.figmapreview"
    minSdk = 26
    targetSdk = 36
    versionCode = 26000110
    versionName = "0.84-media-review-fixes"
  }
  // Keep update compatibility when ANDROID_USER_HOME points at a workspace SDK profile.
  // Credentials remain the Android debug signing defaults; no secrets belong in this file.
  signingConfigs.getByName("debug") {
    storeFile = providers.gradleProperty("prototypeSigningStoreFile")
      .map { file(it) }
      .getOrElse(File(System.getProperty("user.home"), ".android/debug.keystore"))
  }
  buildFeatures { compose = true }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
  implementation(platform("androidx.compose:compose-bom:2026.08.00"))
  implementation("androidx.activity:activity-compose:1.13.0")
  implementation("androidx.core:core:1.19.0")
  implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.foundation:foundation")
  implementation("androidx.compose.material3:material3:1.5.0-alpha27")
  implementation("com.google.guava:guava:33.3.1-android")
}
// Align the small prototype with the AndroidX versions already validated in this workspace.
configurations.configureEach {
  resolutionStrategy.eachDependency {
    val aligned = when (requested.group) {
      "org.jetbrains.kotlinx" -> if (requested.name.startsWith("kotlinx-serialization") || requested.name.startsWith("kotlinx-coroutines")) "1.11.0" else null
      "androidx.lifecycle" -> "2.10.0"
      "androidx.savedstate" -> "1.4.0"
      "androidx.navigationevent" -> "1.0.2"
      "androidx.core" -> if (requested.name in listOf("core", "core-ktx")) "1.19.0" else null
      "androidx.profileinstaller" -> "1.4.1"
      "androidx.concurrent" -> "1.2.0"
      else -> null
    }
    if (aligned != null) useVersion(aligned)
  }
}





































