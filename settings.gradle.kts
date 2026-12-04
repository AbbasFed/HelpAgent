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

rootProject.name = "HelpAgent"
include(":core")
// `-PcoreOnly` leaves out the Android module, so the JVM tests and every evaluation command run
// with only a JDK 17 (no Android SDK). Without the flag the build is unchanged.
if (!gradle.startParameter.projectProperties.containsKey("coreOnly")) include(":app")
