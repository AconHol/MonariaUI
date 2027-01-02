plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ink.music.data.lx"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

// Only the standalone UMD distributions are loaded, with no Node runtime: those files and their licences go into the
// app, not the other 520 (translations, tests, documentation) of the packages.
val scriptLibraries = configurations.create("scriptLibraries")
abstract class PickScripts : Sync() { @get:OutputDirectory abstract val out: DirectoryProperty }
val pickScripts = tasks.register<PickScripts>("pickScripts") {
    from({ scriptLibraries.map(::zipTree) }) {
        include("**/crypto-js/*/crypto-js.js", "**/dayjs/*/dayjs.min.js", "**/qs/*/dist/qs.js", "**/he/*/he.js",
            "**/axios/*/dist/axios.min.js", "**/big-integer/*/BigInteger.min.js", "**/webjars/*/*/LICENSE*")
    }
    includeEmptyDirs = false
    out.set(layout.buildDirectory.dir("scriptLibraries"))
    into(out)
}
androidComponents { onVariants { it.sources.resources?.addGeneratedSourceDirectory(pickScripts, PickScripts::out) } }

val quickJs = "1.1.4"
dependencies {
    api(project(":core:contract"))
    // (the versions MusicFree has; the libraries without a single file of their own are in resources/plugin-libs)
    listOf("crypto-js:4.2.0", "dayjs:1.11.21", "qs:6.15.3", "he:1.2.0", "axios:1.21.1", "big-integer:1.6.52").forEach {
        scriptLibraries("org.webjars.npm:$it") { isTransitive = false }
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
