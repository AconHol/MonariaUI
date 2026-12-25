plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":core:contract"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
}
