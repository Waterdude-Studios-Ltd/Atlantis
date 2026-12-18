package de.waterdu.atlantis.tine.gradle

import de.waterdu.atlantis.tine.gradle.lang.registerLangClass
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
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSet
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JvmVendorSpec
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
import java.security.SecureRandom
import java.util.HexFormat
import java.util.jar.JarFile

/**
 * Sets up a Tine project. The plugin compiles against vanilla Minecraft with Mojang mappings and Parchment, and
 * against Atlantis' common API. It builds a Mojang-named jar. It adds a Fabric server run that loads the Tine through
 * Trident, and a client run that joins this server. Tines are server-only. Thus, the client run does not load the Tine.
 *
 * The build runs Atlantis' annotation processors, which check the Tine's Atlantis annotations and message records.
 *
 * Mixins stay in Mojang names without a refmap. NeoForge runs on Mojang names, and Atlantis itself remaps Tines for
 * Fabric production. Thus, the plugin turns off Loom's mixin annotation processor.
 *
 * The `tineFile` task writes `build/libs/<name>-<version>.tine`, a copy of the jar for the `mods` folder of a server,
 * where the loaders do not see it. With `tine { tineFile = true }` (or `-Ptine.tineFile`), `build` writes it too. The
 * jar stays the artifact that other projects and the Maven publication use.
 *
 * Versions default to the Atlantis release that this plugin was built with. You can override them with the Gradle
 * properties `tine.atlantis`, `tine.minecraft`, `tine.parchment`, `tine.fabricLoader` and `tine.fabricApi`.
 *
 * The `tine { updates { } }` extension configures the Tine's update JSON. `generateUpdateJson` writes it to
 * `build/tine/updates/<id>.json`, and `uploadUpdateJson` uploads it over SFTP. The upload reads the Gradle properties
 * `tine.updates.sftp.host`, `.port`, `.user`, `.password` and `.path`. Each one falls back to the `waterdude.sftp.*`
 * property of the same name (`waterdude.sftp.updatesPath` for the path), if it is set, for example in
 * `~/.gradle/gradle.properties`. Without a path, the upload fails. `-PnewUpdateJson` starts a new update JSON when the
 * URL is not set or the file does not exist yet.
 *
 * The `tine { hotswap { } }` extension configures hotswap for the Tine Server run. By default, the run loads Atlantis'
 * agent with `-javaagent`, turns on Trident's hotswap, reload and file watcher, and turns on RCON. It does not turn on
 * Mixin's own hotswap mode, because that mode does not work with Trident's reload. With `jbr = true`, the Gradle run
 * uses a JetBrains Runtime with enhanced class redefinition. `tineReload` compiles the Tine, sends
 * `atlantis trident reload <id>` to the running server over RCON and waits for the result.
 *
 * `generateLangClass` writes the lang class of `src/main/resources/META-INF/atlantis/lang.toml`, with the `id` of
 * `tine.json` as its mod ID. `tine { lang { packageName, className } }` sets its package (by default the group of the
 * project) and its name (by default `Strings`).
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
        pluginManager.apply(PermissionsPlugin::class.java)

        val versions = TineVersions.load(this)
        val tine = extensions.create<TineExtension>("tine")
        val updates = tine.updates
        val hotswap = tine.hotswap
        tine.tineFile.convention(providers.gradleProperty("tine.tineFile").map { it != "false" }.orElse(false))
        hotswap.enabled.convention(providers.gradleProperty("tine.hotswap.enabled").map { it != "false" }.orElse(true))
        hotswap.jbr.convention(providers.gradleProperty("tine.hotswap.jbr").map { it != "false" }.orElse(false))
        hotswap.watch.convention(true)
        hotswap.rconPort.convention(TineReload.DEFAULT_RCON_PORT)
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
            add("compileOnly", "org.jspecify:jspecify:1.0.0")

            add("modLocalRuntime", "net.fabricmc:fabric-loader:${versions.fabricLoader}")
            add("modLocalRuntime", "net.fabricmc.fabric-api:fabric-api:${versions.fabricApi}+${versions.minecraft}")
            add("modLocalRuntime", "${versions.group}:atlantis-fabric:${versions.atlantisArtifact}")
        }

        addAtlantisCommon(versions)
        TineTests.configure(this)
        TineFile.configure(this, tine.tineFile)
        configureLang(tine.lang)
        configureArtifact(versions, updates)
        configureRuns(loom, versions, hotswap)
        configureUpdates(updates)
    }

    /**
     * Registers `generateLangClass` with the `id` of `src/main/resources/tine.json` as the mod ID. The task reads the
     * ID only when it runs, and fails if the ID is missing and the Tine has a lang file.
     *
     * @param lang the settings of the lang class
     */
    private fun Project.configureLang(lang: LangExtension) {
        LangPlugin.applyConventions(this, lang)
        val id = providers.fileContents(layout.projectDirectory.file("src/main/resources/$TINE_JSON")).asText
            .map { text -> ((JsonSlurper().parseText(text) as? Map<*, *>)?.get("id") as? String).orEmpty() }
        lang.modId.set(id)
        lang.modId.disallowChanges()
        registerLangClass(lang.modId, lang.packageName, lang.className).configure {
            modIdSetting.set("an \"id\" in src/main/resources/$TINE_JSON")
            packageNameSetting.set("tine { lang { packageName = ... } }")
        }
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
     * Adds the Tine Server and Tine Client runs and the `tineReload` task. The Tine Server run gets the Tine's output
     * folders after evaluation, so that folders that other plugins add later, such as Kotlin's, are included.
     *
     * @param loom the Loom extension of the project
     * @param versions the versions that the Tine builds against
     * @param hotswap the hotswap settings of the Tine Server run
     */
    private fun Project.configureRuns(loom: LoomGradleExtensionAPI, versions: TineVersions, hotswap: TineHotswapExtension) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val main = sourceSets.getByName("main")
        val tineRun = sourceSets.create(TINE_RUN)
        configurations.named(tineRun.runtimeClasspathConfigurationName) {
            extendsFrom(configurations.getByName(main.runtimeClasspathConfigurationName))
        }

        val serverDir = layout.projectDirectory.dir(SERVER_RUN_DIR)
        val prepareTineRun = tasks.register("prepareTineRun") {
            group = "tine"
            description = "Accepts the EULA, turns off online mode so the Tine Client can join, and turns on RCON for tineReload in the Tine Server run."
            val eula = serverDir.file("eula.txt").asFile
            val properties = serverDir.file(SERVER_PROPERTIES).asFile
            val rcon = hotswap.enabled
            val rconPort = hotswap.rconPort
            outputs.files(eula, properties)
            outputs.upToDateWhen { false }
            doLast {
                serverDir.asFile.mkdirs()
                eula.writeText("eula=true\n")
                val existing = if (properties.isFile) properties.readLines() else emptyList()
                val managed = if (rcon.get()) listOf(ONLINE_MODE, TineReload.ENABLE_RCON, TineReload.RCON_PORT, TineReload.RCON_PASSWORD) else listOf(ONLINE_MODE)
                val added = mutableListOf("$ONLINE_MODE=false")
                if (rcon.get()) {
                    val password = existing.firstOrNull { it.startsWith("${TineReload.RCON_PASSWORD}=") }?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() } ?: generatePassword()
                    added += listOf("${TineReload.ENABLE_RCON}=true", "${TineReload.RCON_PORT}=${rconPort.get()}", "${TineReload.RCON_PASSWORD}=$password")
                }

                val lines = existing.filterNot { line -> managed.any { line.startsWith("$it=") } }
                properties.writeText((lines + added).joinToString("\n", postfix = "\n"))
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
            programArgs("--quickPlayMultiplayer", "${TineReload.HOST}:${serverPort(serverDir.file(SERVER_PROPERTIES).asFile)}")
        }

        loom.runs.named("server") {
            server()
            configName = "Tine Server"
            source(tineRun)
            runDir(SERVER_RUN_DIR)
            ideConfigGenerated(true)
            programArg("nogui")
        }

        val processResources = tasks.named<ProcessResources>("processResources")
        tasks.register<TineReload>("tineReload") {
            group = "tine"
            description = "Compiles the Tine and asks the running Tine Server to reload it over RCON."
            dependsOn(main.classesTaskName)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(TINE_JSON) }))
            serverProperties.set(serverDir.file(SERVER_PROPERTIES))
            action.convention("reload")
            force.convention(false)
        }

        afterEvaluate {
            loom.runs.named("server") {
                vmArg("-D$DEV_PROPERTY=${tinePaths.get()}")
            }
            configureHotswap(loom, versions, hotswap, tineRun)
        }
    }

    /**
     * Adds the hotswap arguments to the Tine Server run, and the JetBrains Runtime toolchain to its Gradle task if
     * [TineHotswapExtension.jbr] is set. It runs after evaluation, so that Loom has remapped the mod dependencies and
     * the build script has configured the extension.
     *
     * @param loom the Loom extension of the project
     * @param versions the versions that the Tine builds against
     * @param hotswap the hotswap settings of the Tine Server run
     * @param tineRun the source set of the runs
     */
    private fun Project.configureHotswap(loom: LoomGradleExtensionAPI, versions: TineVersions, hotswap: TineHotswapExtension, tineRun: SourceSet) {
        if (!hotswap.enabled.get()) {
            return
        }

        val jbr = hotswap.jbr.get()
        val agent = findAgentJar(tineRun)
        loom.runs.named("server") {
            if (agent != null) {
                vmArg("-javaagent:${agent.absolutePath}")
            }

            vmArgs("-D$HOTSWAP_PROPERTY=true", "-D$WATCH_PROPERTY=${hotswap.watch.get()}")
            hotswap.watchAction.orNull?.let { vmArg("-D$WATCH_ACTION_PROPERTY=$it") }

            if (jbr) {
                vmArgs("-XX:+IgnoreUnrecognizedVMOptions", "-XX:+AllowEnhancedClassRedefinition")
            }
        }

        if (jbr) {
            val launcher = extensions.getByType<JavaToolchainService>().launcherFor {
                languageVersion.set(JavaLanguageVersion.of(versions.java))
                vendor.set(JvmVendorSpec.JETBRAINS)
            }
            tasks.withType<JavaExec>().named { it == SERVER_RUN_TASK }.configureEach {
                javaLauncher.set(launcher)
            }
        }
    }

    /**
     * Finds the Atlantis Fabric jar on the runtime classpath of the runs, if it contains Atlantis' agent. The run uses
     * the remapped jar that is already on its classpath, so that Fabric Loader does not see a second copy of Atlantis.
     *
     * @param tineRun the source set of the runs
     * @return the jar, or `null` if it is missing or has no agent
     */
    private fun Project.findAgentJar(tineRun: SourceSet): File? {
        val jar = runCatching { configurations.getByName(tineRun.runtimeClasspathConfigurationName).files }
            .onFailure { logger.warn("Can't resolve the Tine Server classpath to find Atlantis' agent: ${it.message}") }
            .getOrNull()
            ?.firstOrNull { it.isFile && it.name.startsWith(ATLANTIS_FABRIC) && it.name.endsWith(".jar") }
        if (jar == null) {
            logger.warn("Can't find $ATLANTIS_FABRIC on the Tine Server classpath, so the run doesn't load Atlantis' agent and can't hotswap")
            return null
        }

        val premain = runCatching { JarFile(jar).use { it.manifest?.mainAttributes?.getValue(PREMAIN_CLASS) } }.getOrNull()
        if (premain == null) {
            logger.warn("${jar.name} has no $PREMAIN_CLASS, so the Tine Server run can't load Atlantis' agent. Use a newer Atlantis to hotswap")
            return null
        }

        return jar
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
            newFile.set(flag("newUpdateJson"))
            outputDirectory.set(layout.buildDirectory.dir(UPDATES_DIR))
        }

        tasks.register<UploadUpdateJson>("uploadUpdateJson") {
            group = "tine"
            description = "Uploads the Tine's update JSON over SFTP."
            updates.set(generate.flatMap { it.outputDirectory })
            remotePath.set(sftp("path", "updatesPath"))
            force.set(flag("force"))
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
        const val SERVER_RUN_TASK = "runServer"
        const val ATLANTIS_FABRIC = "atlantis-fabric"
        const val PREMAIN_CLASS = "Premain-Class"
        const val HOTSWAP_PROPERTY = "atlantis.trident.hotswap.enabled"
        const val WATCH_PROPERTY = "atlantis.trident.watch"
        const val WATCH_ACTION_PROPERTY = "atlantis.trident.watch.action"
        const val PASSWORD_BYTES = 16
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

        /**
         * Generates a random RCON password.
         *
         * @return the password, as hexadecimal digits
         */
        fun generatePassword(): String = HexFormat.of().formatHex(ByteArray(PASSWORD_BYTES).also(SecureRandom()::nextBytes))
    }
}

/**
 * Adds Atlantis' common jar to the compile classpath, and to the processor path, so that the build runs Atlantis'
 * annotation processors.
 *
 * @param versions the versions that the Tine builds against
 */
internal fun Project.addAtlantisCommon(versions: TineVersions) {
    val common = "${versions.group}:atlantis-common:${versions.atlantisArtifact}"
    dependencies.add("modCompileOnly", common)
    dependencies.add("annotationProcessor", common)
}
