import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(FileInputStream(localPropertiesFile))
}

android {
    namespace = "ink.music"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "ink.music.local"
        minSdk = 26
        targetSdk = 37
        versionCode = 85
        versionName = "0.28.4"
        // no phone or tablet runs a 32-bit x86 Android
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    // fake: the UI runs on sample data from :core:testing. live: the real backend.
    flavorDimensions += "backend"
    productFlavors {
        create("fake") { dimension = "backend"; applicationIdSuffix = ".fake" }
        create("live") { dimension = "backend" }
    }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.systemProperty("shots.dir", layout.buildDirectory.dir("shots").get().asFile.path) } } }
    signingConfigs {
        create("release") {
            storeFile = file("../jh.keystore")
            storePassword = localProperties.getProperty("KEYSTORE_PASSWORD", "")
            keyAlias = localProperties.getProperty("KEY_ALIAS", "jh")
            keyPassword = localProperties.getProperty("KEY_PASSWORD", "")
            // 仅用 v2 签名：开 v3 会让签名器省略 v2
            enableV2Signing = true
            enableV3Signing = false
        }
    }
    buildTypes {
        // The build to install: R8 + resource shrinking. Compose in a debug build runs several times slower
        // (no optimisation, extra checks), which was most of the "not smooth" feeling. Signed with the debug key
        // for now, so it installs over the debug builds.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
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
                "META-INF/*.kotlin_module",
                "META-INF/DebugProbesKt.bin",
                "DebugProbesKt.bin",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                "META-INF/*.version",
                "META-INF/androidx/**",
            )
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_21; targetCompatibility = JavaVersion.VERSION_21 }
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
