plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// Build output stays on the local disk when requested (e.g. via android/gw on a network share).
// External checkouts without ink.buildRoot use each module's default build/ directory, avoiding cross-drive KSP errors on Windows.
providers.gradleProperty("ink.buildRoot").orNull?.takeIf { it.isNotBlank() }?.let { root ->
    val buildRoot = File(root)
    allprojects {
        layout.buildDirectory.set(File(buildRoot, path.trim(':').replace(':', '/').ifEmpty { "_root" }))
    }
}
