/*
 * Builds the integration test harness, the separate plugin that the restart matrix and the
 * trusted-API probe in the restart procedure install beside the unchanged shipped jar.
 *
 * Input: the same -PpaperApiVersion that scripts/run_gradle_serial.sh passes to the root project.
 * Output: acceptance/build/libs/epicai-guilds-acceptance-<version>.jar, holding only this
 * project's classes and plugin.yml. Paper, Gson, EpicAI Guilds and its bundled SQLite driver are
 * all compileOnly, so they come from the running server and the harness bundles none of them.
 *
 * This project is never packaged into the root shadow jar. The root build's
 * verifyShippedJarExcludesHarness task proves that on every build.
 */
plugins {
    java
}

group = "ai.epic"
version = rootProject.version

val paperApiVersion = providers.gradleProperty("paperApiVersion").orNull
    ?: throw GradleException(
        "Set -PpaperApiVersion to Core's reviewed Paper pin; scripts/run_gradle_serial.sh does this."
    )

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly(project(":"))
    compileOnly("org.xerial:sqlite-jdbc:3.50.3.0")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation(project(":"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.14.0")
    testImplementation("org.assertj:assertj-core:3.27.6")
}

tasks {
    compileJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    compileTestJava {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    processResources {
        val props = mapOf("version" to project.version)
        inputs.properties(props)
        filesMatching("plugin.yml") {
            expand(props)
        }
    }

    jar {
        archiveBaseName.set("epicai-guilds-acceptance")
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

    test {
        useJUnitPlatform()
    }
}
