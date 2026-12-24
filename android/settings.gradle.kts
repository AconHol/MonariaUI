pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Monaria"

include(":app")
include(":ui:theme", ":ui:screens")
include(":core:model", ":core:contract", ":core:testing")
// backend (Codex)
include(":data:cloud", ":data:lx", ":data:repo", ":data:download", ":playback")
