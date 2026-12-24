// Owned by Codex. Implements interfaces from :core:contract (see docs/api-contract.md).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ink.music.data.cloud"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

dependencies {
    api(project(":core:model"))
    api(libs.okhttp)
    api(libs.serialization.json)
    implementation(libs.coroutines.android)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
}
