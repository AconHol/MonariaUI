plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// Build output stays on the local disk, never on the network share.
// Each checkout (main tree, backend worktree) gets its own folder.
val buildRoot = File(System.getProperty("user.home"), ".cache/ink-music-build/" + rootDir.parentFile.name)
allprojects {
    layout.buildDirectory.set(File(buildRoot, path.trim(':').replace(':', '/').ifEmpty { "_root" }))
}
