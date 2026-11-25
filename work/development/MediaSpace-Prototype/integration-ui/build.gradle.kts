plugins { id("com.android.library"); id("org.jetbrains.kotlin.plugin.compose") }
android {
  namespace = "com.mediaspace.prototype"
  compileSdk = 37
  defaultConfig { minSdk = 26 }
  buildFeatures { compose = true }
  compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
androidComponents {
  onVariants { variant ->
    variant.sources.kotlin?.addStaticSourceDirectory("../app/src/main/java")
    variant.sources.res?.addStaticSourceDirectory("../app/src/main/res")
    variant.sources.assets?.addStaticSourceDirectory("../app/src/main/assets")
  }
}
dependencies {
  implementation(platform("androidx.compose:compose-bom:2026.08.00"))
  implementation("androidx.activity:activity-compose:1.13.0")
  implementation("androidx.core:core:1.19.0")
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.foundation:foundation")
  implementation("androidx.compose.material3:material3:1.5.0-alpha27")
  implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
  implementation("com.google.guava:guava:33.3.1-android")
}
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
