// Owned by Codex. Implements interfaces from :core:contract (see docs/api-contract.md).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "ink.music.playback"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    // src/main/cpp: the APE and ALAC decoders
    ndkVersion = "28.2.13676358"
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
            // like the build output: on the local disk when requested
            if (providers.gradleProperty("ink.buildRoot").orNull?.isNotBlank() == true) buildStagingDirectory = layout.buildDirectory.get().asFile.resolveSibling("playback-cxx")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    api(project(":core:contract"))
    implementation(project(":data:repo"))
    implementation(libs.datastore.preferences)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(project(":core:testing"))
}
