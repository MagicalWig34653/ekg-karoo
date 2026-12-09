pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositories { mavenCentral() }
}
rootProject.name = "ekg-karoo"
include(":core")
