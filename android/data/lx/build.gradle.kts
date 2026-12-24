plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ink.music.data.lx"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

val quickJs = "1.1.4"
dependencies {
    api(project(":core:contract"))
    // Only the standalone UMD distributions are loaded, with no Node runtime.
    listOf("crypto-js:4.2.0", "dayjs:1.11.13", "qs:6.14.0", "he:1.2.0").forEach {
        runtimeOnly("org.webjars.npm:$it") { isTransitive = false }
    }
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.coroutines.android)
    implementation("io.github.dokar3:quickjs-kt-android:$quickJs")
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
}

configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("io.github.dokar3:quickjs-kt-android"))
            .using(module("io.github.dokar3:quickjs-kt-jvm:$quickJs"))
    }
}
