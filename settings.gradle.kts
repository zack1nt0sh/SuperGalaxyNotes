pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "SuperGalaxyNotes"

// Pure-Kotlin engine (model, geometry, storage). Separate build so it can be tested without
// the Android SDK and reused by other front-ends (e.g. a pen-enabled Chromium browser).
includeBuild("ink-core")

include(":ink-android")
include(":app")
