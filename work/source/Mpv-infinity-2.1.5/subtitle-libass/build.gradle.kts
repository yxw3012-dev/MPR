plugins {
    id("com.android.library")
}

val prebuiltNativeDir = providers.gradleProperty("prebuiltNativeDir").orNull?.let { path ->
    rootProject.file(path).apply { require(isDirectory) { "prebuiltNativeDir must name an existing directory" } }.absolutePath
}

android {
    namespace = "androidx.media3.subtitle.libass"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
        if (prebuiltNativeDir == null) {
            externalNativeBuild {
                cmake {
                    cppFlags += listOf("-std=c++17", "-fvisibility=hidden")
                    arguments += listOf("-DMEDIA3_LIBASS_USE_SYSTEM_LIBASS=OFF")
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
        packaging.jniLibs.keepDebugSymbols += "**/*.so"
    }

    buildFeatures { buildConfig = false }
    buildTypes {
        create("preview") {
            initWith(getByName("release"))
        }
    }
    packaging { jniLibs { useLegacyPackaging = false } }
}

dependencies {
    api("androidx.media3:media3-common:1.6.1")
    api("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.annotation:annotation:1.9.1")
    testImplementation("junit:junit:4.13.2")
}

if (prebuiltNativeDir != null) {
    androidComponents.onVariants { variant ->
        variant.sources.jniLibs?.addStaticSourceDirectory("$prebuiltNativeDir/subtitle")
    }
}
