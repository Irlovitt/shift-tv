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
        // LibretroDroid (the emulator engine) is published on JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "ShiftTV"
include(":app")
include(":stream")
// Shift for Linux PCs (Compose for Desktop).
include(":desktop")
// Code shared by both.
include(":shared")
