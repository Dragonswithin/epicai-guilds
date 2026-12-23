/*
 * Builds the EpicAI Guilds Paper plugin against EpicAI-Core's public API.
 *
 * Inputs: -PpaperApiVersion (Core's reviewed Paper pin) and -PepicAiCoreApiJar (or the
 * EPIC_AI_CORE_API_JAR environment variable), the exact epicai-core-api jar Core's apiJar task
 * built; scripts/run_gradle_serial.sh supplies both, so the plugin pins no Paper build of its own.
 * Output: build/libs/epicai-guilds-<version>.jar, a shadow jar that bundles SQLite, HikariCP and
 * the SLF4J binding and never bundles a Core class. That jar is also a program: its main class,
 * ai.epic.guilds.tools.ToolMcp, connects an AI assistant to the running plugin (README.md, "Connect
 * an assistant"). It uses the JDK alone, because Paper and Core are not there then.
 *
 * verifyEpicAiCoreApiBoundary runs with `check` and `assemble`: sources may name no ai.epic.core
 * package but ai.epic.core.api, the API jar must hold only API classes, and the plugin jar must
 * bundle no Core class. Player-facing features use Paper directly.
 *
 * The acceptance harness is the separate :acceptance project. verifyShippedJarExcludesHarness
 * runs with `check` and `assemble` and proves the shipped jar holds none of it, and that the
 * harness jar bundles nothing of the shipped plugin or of Core.
 */
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

plugins {
    java
    id("com.gradleup.shadow") version "9.3.2"
}

group = "ai.epic"
version = "0.1.0-SNAPSHOT"

val paperApiVersion = providers.gradleProperty("paperApiVersion").orNull
    ?: throw GradleException(
        "Set -PpaperApiVersion to Core's reviewed Paper pin; scripts/run_gradle_serial.sh does this."
    )
val epicAiCoreApiJarPath = providers.gradleProperty("epicAiCoreApiJar")
    .orElse(providers.environmentVariable("EPIC_AI_CORE_API_JAR"))
    .orNull
    ?: throw GradleException(
        "Set -PepicAiCoreApiJar=/path/to/epicai-core-api.jar or EPIC_AI_CORE_API_JAR; " +
            "EpicAI Guilds compiles against EpicAI-Core's API artifact only."
    )
val epicAiCoreApiJar = file(epicAiCoreApiJarPath)
if (!epicAiCoreApiJar.isFile) {
    throw GradleException("EpicAI-Core API artifact does not exist: $epicAiCoreApiJar")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly(files(epicAiCoreApiJar))
    compileOnly("de.bluecolored:bluemap-api:2.7.6")
    compileOnly("com.sk89q.worldedit:worldedit-bukkit:7.4.4")
    compileOnly("com.discordsrv:discordsrv:1.30.5")

    implementation("org.xerial:sqlite-jdbc:3.50.3.0")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.slf4j:slf4j-jdk14:2.0.17")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation(files(epicAiCoreApiJar))
    testImplementation("com.discordsrv:discordsrv:1.30.5")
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

    // The thin jar is not deployable (it lacks SQLite and HikariCP); classify it so the shadow
    // jar is the only unclassified artifact and the two never write the same file.
    jar {
        archiveClassifier.set("plain")
    }

    shadowJar {
        from("LICENSE") { into("META-INF/epicai-guilds") }
        archiveClassifier.set("")
        mergeServiceFiles()
        // Not manifest.attributes: shadow's manifest writes through to the thin jar's.
        mainClass.set("ai.epic.guilds.tools.ToolMcp")
    }

    build {
        dependsOn(shadowJar)
    }

    test {
        useJUnitPlatform()
        // DiscordSRV publishes a fat jar with older, unrelocated SnakeYAML and SLF4J classes.
        // Paper's libraries must win in tests, as they do in the server's parent classloader.
        val discordSrvJars = classpath.filter { it.name.startsWith("discordsrv-") }
        classpath = files(classpath.minus(discordSrvJars), discordSrvJars)
    }
}

val verifyEpicAiCoreApiBoundary = tasks.register("verifyEpicAiCoreApiBoundary") {
    group = "verification"
    description = "Proves every EpicAI-Core reference and artifact stays on the public API."
    dependsOn(tasks.shadowJar)
    // Locals only: a task action may not capture the build script under the configuration cache.
    val root = layout.projectDirectory.asFile
    val apiJar = epicAiCoreApiJar
    val sources = fileTree(root) {
        include("src/**/*.java")
        include("acceptance/src/**/*.java")
        exclude("**/build/**")
    }
    val pluginJar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.files(sources)
    inputs.file(apiJar)
    inputs.file(pluginJar)
    doLast {
        val coreReference = Regex("""ai\.epic\.core(?:\.[A-Za-z_][A-Za-z0-9_]*)+""")
        val forbiddenReferences = sources.files.flatMap { source ->
            coreReference.findAll(source.readText()).mapNotNull { match ->
                val reference = match.value
                if (reference == "ai.epic.core.api" || reference.startsWith("ai.epic.core.api.")) {
                    null
                } else {
                    "${source.relativeTo(root)}: $reference"
                }
            }.toList()
        }
        if (forbiddenReferences.isNotEmpty()) {
            throw GradleException(
                "EpicAI Guilds may reference only ai.epic.core.api:\n" +
                    forbiddenReferences.sorted().joinToString("\n")
            )
        }
        ZipFile(apiJar).use { archive ->
            val entries = archive.entries().asSequence().filter { !it.isDirectory }.toList()
            val runtimeEntries = entries.map { it.name }.filter {
                it.startsWith("ai/epic/core/") && !it.startsWith("ai/epic/core/api/")
            }
            if (runtimeEntries.isNotEmpty()) {
                throw GradleException(
                    "The EpicAI-Core API artifact carries runtime classes:\n" +
                        runtimeEntries.sorted().joinToString("\n")
                )
            }
            if (archive.getEntry("ai/epic/core/api/EpicAiCoreApi.class") == null) {
                throw GradleException("The API artifact has no EpicAiCoreApi.class.")
            }
            if (archive.getEntry("plugin.yml") != null) {
                throw GradleException("The API artifact must not be a deployable Paper plugin.")
            }
        }
        ZipFile(pluginJar.get().asFile).use { archive ->
            val bundled = archive.entries().asSequence()
                .map { it.name }.filter { it.startsWith("ai/epic/core/") }.toList()
            if (bundled.isNotEmpty()) {
                throw GradleException(
                    "The EpicAI Guilds jar bundles EpicAI-Core classes:\n" +
                        bundled.sorted().joinToString("\n")
                )
            }
        }
    }
}

val verifyShippedJarExcludesHarness = tasks.register("verifyShippedJarExcludesHarness") {
    group = "verification"
    description = "Proves the shipped jar holds no acceptance-harness code, and the harness bundles no plugin."
    dependsOn(tasks.shadowJar, ":acceptance:jar")
    val root = layout.projectDirectory.asFile
    val pluginJar = tasks.shadowJar.flatMap { it.archiveFile }
    val harnessJar = root.resolve("acceptance/build/libs/epicai-guilds-acceptance-$version.jar")
    val harnessSources = fileTree(root.resolve("acceptance/src/main/java")) { include("**/*.java") }
    inputs.file(pluginJar)
    inputs.file(harnessJar)
    inputs.files(harnessSources)
    doLast {
        val harnessPrefix = "ai/epic/guilds/acceptance/"
        // Everything that names the harness or the HELGuilds data-folder failpoint it replaced.
        val forbiddenText = listOf(
            "ai/epic/guilds/acceptance",
            "ai.epic.guilds.acceptance",
            "guildsaccept",
            "GUILDS_ACCEPT",
            "EpicAI-GuildsAcceptance",
            "AtomicAcceptanceFailpoint",
            ".atomic-acceptance-failpoint",
        ).map { it.toByteArray(Charsets.UTF_8) }
        fun ByteArray.holds(needle: ByteArray): Boolean =
            (0..size - needle.size).any { start ->
                needle.indices.all { offset -> this[start + offset] == needle[offset] }
            }

        val harnessEntries = ZipFile(harnessJar).use { archive ->
            val entries = archive.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            val classes = entries.filter { it.endsWith(".class") }
            val strays = entries.filter {
                !it.startsWith(harnessPrefix) && it != "plugin.yml" && !it.startsWith("META-INF/")
            }
            if (strays.isNotEmpty()) {
                throw GradleException(
                    "The acceptance harness jar bundles foreign entries:\n" + strays.sorted().joinToString("\n")
                )
            }
            if (classes.none { it.endsWith("GuildsAcceptancePlugin.class") }) {
                throw GradleException("The acceptance harness jar has no plugin class.")
            }
            classes
        }
        val allowedImport = Regex("""^import (?:static )?ai\.epic\.guilds\.(?:api|spi|acceptance)\b""")
        val internalImports = harnessSources.files.flatMap { source ->
            source.readLines().filter {
                it.startsWith("import ai.epic.guilds.") && !allowedImport.containsMatchIn(it)
            }.map { "${source.name}: $it" }
        }
        if (internalImports.isNotEmpty()) {
            throw GradleException(
                "The acceptance harness may use only ai.epic.guilds.api and .spi:\n" +
                    internalImports.sorted().joinToString("\n")
            )
        }

        val file = pluginJar.get().asFile
        var scanned = 0
        ZipFile(file).use { archive ->
            val names = archive.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toSet()
            val leaked = names.filter { it.startsWith(harnessPrefix) } + harnessEntries.filter { it in names }
            if (leaked.isNotEmpty()) {
                throw GradleException(
                    "The shipped jar holds harness classes:\n" + leaked.toSortedSet().joinToString("\n")
                )
            }
            // Bundled libraries cannot name the harness; scan what this project wrote.
            val own = archive.entries().asSequence().filter {
                !it.isDirectory && (it.name.startsWith("ai/epic/guilds/") || !it.name.contains('/'))
            }.toList()
            val mentions = own.filter { entry ->
                scanned++
                val bytes = archive.getInputStream(entry).use { it.readBytes() }
                forbiddenText.any { bytes.holds(it) }
            }.map { it.name }
            if (mentions.isNotEmpty()) {
                throw GradleException(
                    "The shipped jar names the acceptance harness:\n" + mentions.sorted().joinToString("\n")
                )
            }
        }
        val sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
        logger.lifecycle(
            "shipped_jar_no_harness=pass sha256=$sha256 scanned_entries=$scanned " +
                "harness_classes_absent=${harnessEntries.size}"
        )
    }
}

tasks.check {
    dependsOn(verifyEpicAiCoreApiBoundary, verifyShippedJarExcludesHarness)
}

tasks.assemble {
    dependsOn(verifyEpicAiCoreApiBoundary, verifyShippedJarExcludesHarness)
}
