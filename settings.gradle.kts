pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
// karoo-ext liegt nur auf GitHub Packages. Zugang (Lino, Frage E74CE52E): die vorhandene gh-Anmeldung, nur zum
// Lesen dieser einen Bibliothek; nichts davon steht im Repo. Ersatzweg: Umgebungsvariable GITHUB_TOKEN.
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
