package de.waterdu.atlantis.tine.gradle

import de.waterdu.atlantis.tine.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.tine.gradle.remote.UpdateJson
import de.waterdu.atlantis.tine.gradle.remote.UploadUpdateJson
import groovy.json.JsonSlurper
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.logging.Logger
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.maven
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.gradle.language.jvm.tasks.ProcessResources
import java.io.File
import java.net.URI

/**
 * Sets up a Tine project. The plugin compiles against vanilla Minecraft with Mojang mappings and Parchment, and
 * against Atlantis' common API. It builds a Mojang-named jar. It adds a Fabric server run that loads the Tine through
 * Trident, and a client run that joins this server. Tines are server-only. Thus, the client run does not load the Tine.
 *
 * Mixins stay in Mojang names without a refmap. NeoForge runs on Mojang names, and Atlantis itself remaps Tines for
 * Fabric production. Thus, the plugin turns off Loom's mixin annotation processor.
 *
 * Versions default to the Atlantis release that this plugin was built with. You can override them with the Gradle
 * properties `tine.atlantis`, `tine.minecraft`, `tine.parchment`, `tine.fabricLoader` and `tine.fabricApi`.
 *
 * The `tine { updates { } }` extension configures the Tine's update JSON. `generateUpdateJson` writes it to
 * `build/tine/updates/<id>.json`, and `uploadUpdateJson` uploads it over SFTP. The upload reads the Gradle properties
 * `tine.updates.sftp.host`, `.port`, `.user`, `.password` and `.path`, which fall back to `waterdude.sftp.host`,
 * `.port`, `.user`, `.password` and `waterdude.sftp.updatesPath`.
 */
class TinePlugin : Plugin<Project> {

    /**
     * Applies the plugin to a Tine project.
     *
     * @param project the Tine project
     */
    override fun apply(project: Project) = with(project) {
        pluginManager.apply("java")
        pluginManager.apply("fabric-loom")

        val versions = TineVersions.load(this)
        val updates = extensions.create<TineExtension>("tine").updates
        updates.minecraft.convention(listOf(versions.minecraft))
        updates.recommended.convention(provider { UpdateJson.isRecommendedByDefault(version.toString()) })

        repositories.apply {
            mavenLocal()
            mavenCentral()
            maven("https://maven.fabricmc.net/") { name = "Fabric" }
            exclusiveContent {
                forRepository { maven("https://maven.parchmentmc.org") { name = "ParchmentMC" } }
                filter { includeGroup("org.parchmentmc.data") }
            }
            maven("https://waterdu.de/maven") {
                name = "Waterdude"
                content { includeGroupAndSubgroups(versions.group) }
            }
        }

        extensions.configure<JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(versions.java))
        }
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(versions.java)
        }

        val loom = extensions.getByType<LoomGradleExtensionAPI>()
        loom.mixin.useLegacyMixinAp.set(false)
        dependencies.apply {
            add("minecraft", "com.mojang:minecraft:${versions.minecraft}")
            add("mappings", loom.layered {
                officialMojangMappings()
                parchment("org.parchmentmc.data:parchment-${versions.minecraft}:${versions.parchment}@zip")
            })
            add("modCompileOnly", "${versions.group}:atlantis-common:${versions.atlantisArtifact}")
            add("compileOnly", "org.jspecify:jspecify:1.0.0")

            add("modLocalRuntime", "net.fabricmc:fabric-loader:${versions.fabricLoader}")
            add("modLocalRuntime", "net.fabricmc.fabric-api:fabric-api:${versions.fabricApi}+${versions.minecraft}")
            add("modLocalRuntime", "${versions.group}:atlantis-fabric:${versions.atlantisArtifact}")
        }

        configureArtifact(versions, updates)
        configureRuns(loom)
        configureUpdates(updates)
    }

    /**
     * Expands the tokens in `tine.json`, checks it, and makes the jar Mojang-named.
     *
     * @param versions the versions that the Tine builds against
     * @param updates the settings of the Tine's update JSON
     */
    private fun Project.configureArtifact(versions: TineVersions, updates: TineUpdatesExtension) {
        tasks.named<ProcessResources>("processResources") {
            val baseTokens = mapOf(
                "version" to project.version.toString(),
                "atlantisVersion" to versions.atlantis,
                "minecraftVersion" to versions.minecraft
            )
            val updatesUrl = updates.url
            val tokens = updatesUrl.map { baseTokens + (UPDATES_URL_TOKEN to it) }.orElse(baseTokens)
            inputs.properties(baseTokens)
            inputs.property(UPDATES_URL_TOKEN, updatesUrl).optional(true)
            filesMatching(TINE_JSON) {
                filter { line -> tokens.get().entries.fold(line) { expanded, (key, value) -> expanded.replace("\${$key}", value) } }
            }
            doLast {
                checkTineJson(destinationDir.resolve(TINE_JSON), updatesUrl.orNull, logger)
            }
        }

        tasks.named<Jar>("jar") {
            archiveClassifier.set("")
            destinationDirectory.set(layout.buildDirectory.dir("libs"))
        }
        tasks.matching { it.name == "remapJar" || it.name == "remapSourcesJar" }.configureEach {
            enabled = false
        }
    }

    /**
     * Adds the Tine Server and Tine Client runs.
     *
     * @param loom the Loom extension of the project
     */
    private fun Project.configureRuns(loom: LoomGradleExtensionAPI) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val main = sourceSets.getByName("main")
        val tineRun = sourceSets.create(TINE_RUN)
        configurations.named(tineRun.runtimeClasspathConfigurationName) {
            extendsFrom(configurations.getByName(main.runtimeClasspathConfigurationName))
        }

        val serverDir = layout.projectDirectory.dir(SERVER_RUN_DIR)
        val prepareTineRun = tasks.register("prepareTineRun") {
            group = "tine"
            description = "Accepts the EULA and turns off online mode for the Tine Server run, so the Tine Client can join it."
            val eula = serverDir.file("eula.txt").asFile
            val properties = serverDir.file(SERVER_PROPERTIES).asFile
            outputs.files(eula, properties)
            outputs.upToDateWhen { false }
            doLast {
                serverDir.asFile.mkdirs()
                eula.writeText("eula=true\n")
                val lines = if (properties.isFile) properties.readLines().filterNot { it.startsWith("$ONLINE_MODE=") } else emptyList()
                properties.writeText((lines + "$ONLINE_MODE=false").joinToString("\n", postfix = "\n"))
            }
        }
        tasks.named(tineRun.classesTaskName) {
            dependsOn(main.classesTaskName, prepareTineRun)
            val outputDirs = provider { tineRun.output.classesDirs.files + listOfNotNull(tineRun.output.resourcesDir) }
            doLast {
                outputDirs.get().forEach { it.mkdirs() }
            }
        }

        val tinePaths = provider {
            (main.output.classesDirs.files + listOfNotNull(main.output.resourcesDir)).joinToString(File.pathSeparator) { it.absolutePath }
        }
        loom.runs.named("client") {
            client()
            configName = "Tine Client"
            source(tineRun)
            runDir(CLIENT_RUN_DIR)
            ideConfigGenerated(true)
            programArgs("--quickPlayMultiplayer", "localhost:${serverPort(serverDir.file(SERVER_PROPERTIES).asFile)}")
        }
        loom.runs.named("server") {
            server()
            configName = "Tine Server"
            source(tineRun)
            runDir(SERVER_RUN_DIR)
            ideConfigGenerated(true)
            vmArg("-D$DEV_PROPERTY=${tinePaths.get()}")
            programArg("nogui")
        }
    }

    /**
     * Adds the `generateUpdateJson` and `uploadUpdateJson` tasks.
     *
     * @param settings the settings of the Tine's update JSON
     */
    private fun Project.configureUpdates(settings: TineUpdatesExtension) {
        val processResources = tasks.named<ProcessResources>("processResources")
        val tineVersion = provider { version.toString() }
        fun flag(name: String): Provider<Boolean> = providers.gradleProperty(name).map { it != "false" }.orElse(false)
        fun sftp(key: String, fallback: String = key): Provider<String> =
            providers.gradleProperty("tine.updates.sftp.$key").orElse(providers.gradleProperty("waterdude.sftp.$fallback"))

        val generate = tasks.register<GenerateUpdateJson>("generateUpdateJson") {
            group = "tine"
            description = "Merges this version into the Tine's update JSON and writes it to build/tine/updates."
            dependsOn(processResources)
            url.set(settings.url)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(TINE_JSON) }))
            version.set(tineVersion)
            homepage.set(settings.homepage)
            changelog.set(settings.changelog)
            changelogFile.set(settings.changelogFile)
            recommended.set(settings.recommended)
            minecraft.set(settings.minecraft)
            force.set(flag("force"))
            outputDirectory.set(layout.buildDirectory.dir(UPDATES_DIR))
        }

        tasks.register<UploadUpdateJson>("uploadUpdateJson") {
            group = "tine"
            description = "Uploads the Tine's update JSON over SFTP."
            updates.set(generate.flatMap { it.outputDirectory })
            remotePath.set(sftp("path", "updatesPath"))
            host.set(sftp("host"))
            port.set(sftp("port").orElse("22").map(String::toInt))
            user.set(sftp("user"))
            password.set(sftp("password"))
            dryRun.set(flag("dryRun"))
        }
    }

    /**
     * Reads the server port of the Tine Server run.
     *
     * @param properties the `server.properties` file of the run
     * @return the port, or the default port if the file does not set one
     */
    private fun serverPort(properties: File): String {
        val port = if (properties.isFile) properties.readLines().firstOrNull { it.startsWith("server-port=") }?.substringAfter('=')?.trim() else null
        return port?.takeIf { it.isNotEmpty() } ?: DEFAULT_PORT
    }

    /**
     * Checks the processed `tine.json`.
     *
     * @param file the processed `tine.json`
     * @param updatesUrl the URL set in `tine { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the file is missing or invalid
     */
    private fun checkTineJson(file: File, updatesUrl: String?, logger: Logger) {
        if (!file.isFile) {
            throw GradleException("Tines need a $TINE_JSON in src/main/resources, see https://waterdu.de/atlantis/schemas/tine.schema.json")
        }

        val metadata = JsonSlurper().parse(file) as? Map<*, *> ?: throw GradleException("$TINE_JSON must be a JSON object")
        val id = metadata["id"] as? String
        if (id == null || !ID.matches(id)) {
            throw GradleException("$TINE_JSON has invalid id '$id', IDs may only contain [a-z0-9_.-]")
        }

        if (metadata["version"] !is String) {
            throw GradleException("$TINE_JSON is missing a version")
        }

        checkUpdatesUrl(metadata[UPDATES_URL], updatesUrl, logger)

        val mixins = metadata["mixins"] ?: return
        if (mixins !is List<*> || mixins.any { it !is String }) {
            throw GradleException("$TINE_JSON has invalid mixins, they must be a list of mixin config paths")
        }

        mixins.filterIsInstance<String>().filterNot { file.resolveSibling(it).isFile }.takeIf { it.isNotEmpty() }?.let { missing ->
            throw GradleException("$TINE_JSON lists mixin configs that aren't in src/main/resources: ${missing.joinToString()}")
        }
    }

    /**
     * Checks the `updates_url` of `tine.json` and warns if it does not agree with the extension.
     *
     * @param value the value of `updates_url` in `tine.json`, or `null` if it is missing
     * @param expected the URL set in `tine { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the value is not an HTTP or HTTPS URL
     */
    private fun checkUpdatesUrl(value: Any?, expected: String?, logger: Logger) {
        if (value == null) {
            if (expected != null) {
                logger.warn("tine.updates.url is set, but $TINE_JSON has no $UPDATES_URL, so Atlantis can't check the Tine for updates. Add \"$UPDATES_URL\": \"\${$UPDATES_URL_TOKEN}\"")
            }
            return
        }

        if (value !is String) {
            throw GradleException("$TINE_JSON has invalid $UPDATES_URL, it must be a URL string")
        }

        if ("\${$UPDATES_URL_TOKEN}" in value) {
            throw GradleException("$TINE_JSON uses \${$UPDATES_URL_TOKEN}, but tine.updates.url isn't set")
        }

        val uri = runCatching { URI(value) }.getOrNull()
        if (uri == null || uri.scheme !in HTTP_SCHEMES || uri.host == null) {
            throw GradleException("$TINE_JSON has invalid $UPDATES_URL '$value', it must be an http or https URL")
        }

        if (expected != null && expected != value) {
            logger.warn("$TINE_JSON has $UPDATES_URL '$value', but tine.updates.url is '$expected'. generateUpdateJson reads and writes the file at tine.updates.url")
        }
    }

    private companion object {
        const val TINE_JSON = "tine.json"
        const val UPDATES_URL = "updates_url"
        const val UPDATES_URL_TOKEN = "updatesUrl"
        const val UPDATES_DIR = "tine/updates"
        const val TINE_RUN = "tineRun"
        const val SERVER_RUN_DIR = "run/server"
        const val CLIENT_RUN_DIR = "run/client"
        const val SERVER_PROPERTIES = "server.properties"
        const val ONLINE_MODE = "online-mode"
        const val DEFAULT_PORT = "25565"
        const val DEV_PROPERTY = "atlantis.trident.dev"
        val ID = Regex("[a-z0-9_.-]+")
        val HTTP_SCHEMES = setOf("http", "https")
    }
}
