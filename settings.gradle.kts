pluginManagement {
    repositories { gradlePluginPortal(); google(); mavenCentral() }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://build-artifacts.signal.org/libraries/maven/") {
            name = "SignalBuildArtifacts"
            content { includeGroup("org.signal") }
        }
    }
}
rootProject.name = "kumpelfunk"
include(":core", ":server", ":app")
