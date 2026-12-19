/*
 * Build of the EpicAI Guilds Paper plugin (see build.gradle.kts) and its integration test harness
 * (acceptance/build.gradle.kts), a separate plugin jar that never ships.
 */
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        maven("https://repo.bluecolored.de/releases/")
        maven("https://maven.enginehub.org/repo/")
        // DiscordSRV's optional public chat API; never bundled with Guilds.
        maven("https://nexus.scarsz.me/content/groups/public/") {
            content { includeGroup("com.discordsrv") }
        }
    }
}

rootProject.name = "epicai-guilds"
include("acceptance")
