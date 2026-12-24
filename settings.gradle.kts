pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
// karoo-ext is only on GitHub Packages, and GitHub wants a login even for public packages: $GITHUB_TOKEN, otherwise the
// login of the gh command line tool (needs the scope read:packages).
val githubToken: String by lazy {
    System.getenv("GITHUB_TOKEN")?.takeIf { it.isNotBlank() }
        ?: providers.exec { commandLine("gh", "auth", "token") }.standardOutput.asText.get().trim()
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://maven.pkg.github.com/hammerheadnav/karoo-ext")
            content { includeGroup("io.hammerhead") }
            credentials { username = "gh"; password = githubToken }
        }
    }
}
rootProject.name = "ekg-karoo"
include(":core", ":transfer", ":app")
