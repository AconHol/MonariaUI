plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "ink.music"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "ink.music.local"
        minSdk = 26
        targetSdk = 37
        versionCode = 86
        versionName = "0.28.5"
        // no phone or tablet runs a 32-bit x86 Android
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    // fake: the UI runs on sample data from :core:testing. live: the real backend.
    flavorDimensions += "backend"
    productFlavors {
        create("fake") { dimension = "backend"; applicationIdSuffix = ".fake" }
        create("live") { dimension = "backend" }
    }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.systemProperty("shots.dir", layout.buildDirectory.dir("shots").get().asFile.path) } } }
    buildTypes {
        // The build to install: R8 + resource shrinking. Compose in a debug build runs several times slower
        // (no optimisation, extra checks), which was most of the "not smooth" feeling. Signed with the debug key
        // for now, so it installs over the debug builds.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    // The small fonts are memory-mapped from the APK; the large ones are packed already (BundledFonts).
    androidResources { noCompress += listOf("ttf", "xz") }
    packaging {
        dex {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "DebugProbesKt.bin",
                "META-INF/DebugProbesKt.bin",
                "META-INF/*.version",
                "META-INF/androidx/**",
            )
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    implementation(project(":ui:screens"))
    implementation(project(":core:contract"))
    "fakeImplementation"(project(":core:testing"))
    "liveImplementation"(project(":data:repo"))
    "liveImplementation"(project(":data:download"))
    "liveImplementation"(project(":playback"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
