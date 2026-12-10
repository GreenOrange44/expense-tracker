// Gradle reads this file first. It says WHERE to download plugins and libraries
// from, and WHICH modules make up the project.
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

rootProject.name = "ExpenseTracker"
include(":app")     // the Android app
include(":parser")  // pure Kotlin: SMS/notification parsers (architecture A2)
