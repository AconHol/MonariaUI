plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

subprojects {
    tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
        // Hilt 2.61 内置的 kotlin-metadata 最高只支持 2.4.0，Kotlin 2.5 默认输出 2.5.0 会导致 Hilt 聚合编译失败
        compilerOptions.freeCompilerArgs.add("-Xmetadata-version=2.4.0")
    }
}
