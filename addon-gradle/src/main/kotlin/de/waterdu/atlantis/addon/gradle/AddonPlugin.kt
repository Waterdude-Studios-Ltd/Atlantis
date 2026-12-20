package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.lang.registerLangClass
import de.waterdu.atlantis.addon.gradle.remote.GenerateUpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UpdateJson
import de.waterdu.atlantis.addon.gradle.remote.UploadUpdateJson
import de.waterdu.atlantis.addon.gradle.runs.AddonRunsExtension
import de.waterdu.atlantis.addon.gradle.runs.AddonStop
import de.waterdu.atlantis.addon.gradle.runs.Cell
import de.waterdu.atlantis.addon.gradle.runs.IntegrationArtifacts
import de.waterdu.atlantis.addon.gradle.runs.PrepareAddonRun
import de.waterdu.atlantis.addon.gradle.runs.RunFolders
import groovy.json.JsonSlurper
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.logging.Logger
import org.gradle.api.plugins.JavaPlugin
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
 * Sets up an addon project. The plugin compiles against vanilla Minecraft with Mojang mappings and Parchment, and
 * against Atlantis' common API. It builds a Mojang-named jar. It adds a Fabric server run that loads the addon through
 * Trident, and a client run that joins this server. The client run has Atlantis but does not load the addon, so the
 * messages and synced values of the addon are off for it. To try them, put the addon jar in
 * `run/client/config/atlantis/trident`.
 *
 * The build runs Atlantis' annotation processors. They check the addon's Atlantis annotations, such as an
 * `@Addon.Setup` method that is not static, and its message records: each `AddonMessage` is a record whose components
 * Atlantis can send, each `AddonRequest` gives a reply type that Atlantis can send, and no two messages have one ID.
 *
 * Mixins stay in Mojang names without a refmap. NeoForge runs on Mojang names, and Atlantis itself remaps addons for
 * Fabric production. Thus, the plugin turns off Loom's mixin annotation processor.
 *
 * The `addonFile` task writes `build/libs/<name>-<version>.addon`, a copy of the jar for the `mods` folder of a server,
 * where the loaders do not see it. With `addon { addonFile = true }` (or `-Paddon.addonFile`), `build` writes it too.
 * The jar stays the artifact that other projects and the Maven publication use.
 *
 * Versions default to the Atlantis release that this plugin was built with. You can override each one with the Gradle
 * property `addon.<key>` of [AddonVersions], for example `addon.atlantis` or `addon.fabricApi`.
 *
 * The settings plugin `de.waterdu.atlantis.addon.settings` selects the cells of the run matrix in `addonRuns { }`. This
 * plugin reads the selection, or Fabric with no integration if the settings plugin is not applied. Each selected cell
 * gets a prepare task, `prepareAddonRun<cell>`, which writes the cell's game folders in `run/<cell>` (see
 * [PrepareAddonRun] and [RunFolders]). The addons that this addon depends on go in the `addonRuntime` configuration,
 * and each prepare task installs them on its server. `addonStop` stops the server of the active cell over RCON, and
 * `addonReload` reloads the addon on it. Both take `--cell` to name another cell.
 *
 * The `addon { updates { } }` extension configures the addon's update JSON. `generateUpdateJson` writes it to
 * `build/addon/updates/<id>.json`, and `uploadUpdateJson` uploads it over SFTP. The upload reads the Gradle properties
 * `addon.updates.sftp.host`, `.port`, `.user`, `.password` and `.path`. Each one falls back to the `waterdude.sftp.*`
 * property of the same name (`waterdude.sftp.updatesPath` for the path), if it is set, for example in
 * `~/.gradle/gradle.properties`. Without a path, the upload fails. `-PnewUpdateJson` starts a new update JSON when the
 * URL is not set or the file does not exist yet.
 *
 * The `addon { hotswap { } }` extension configures hotswap for the addon Server run. By default, the run loads
 * Atlantis' agent with `-javaagent`, turns on Trident's hotswap, reload and file watcher, and turns on RCON. It does
 * not turn on Mixin's own hotswap mode, because that mode does not work with Trident's reload. With `jbr = true`, the
 * Gradle run uses a JetBrains Runtime with enhanced class redefinition. `addonReload` compiles the addon, sends
 * `atlantis trident reload <id>` to the running server over RCON and waits for the result.
 *
 * `generateLangClass` writes the lang class of `src/main/resources/META-INF/atlantis/lang.toml`, with the `id` of
 * `addon.json` as its mod ID. `addon { lang { packageName, className } }` sets its package (by default the group of the
 * project) and its name (by default `Strings`).
 */
class AddonPlugin : Plugin<Project> {

    /**
     * Applies the plugin to an addon project.
     *
     * @param project the addon project
     */
    override fun apply(project: Project) = with(project) {
        pluginManager.apply("java")
        pluginManager.apply("fabric-loom")
        pluginManager.apply(PermissionsPlugin::class.java)

        val versions = AddonVersions.load { findProperty(it)?.toString() }
        val runs = AddonRunsExtension.find(gradle)
        val cells = AddonRunsExtension.cellsOf(gradle)
        logger.info("Addon run cells: ${cells.joinToString()}")
        val addon = extensions.create<AddonExtension>("addon")
        val updates = addon.updates
        val hotswap = addon.hotswap
        addon.addonFile.convention(providers.gradleProperty("addon.addonFile").map { it != "false" }.orElse(false))
        hotswap.enabled.convention(providers.gradleProperty("addon.hotswap.enabled").map { it != "false" }.orElse(true))
        hotswap.jbr.convention(providers.gradleProperty("addon.hotswap.jbr").map { it != "false" }.orElse(false))
        hotswap.watch.convention(true)
        hotswap.rconPort.convention(AddonReload.DEFAULT_RCON_PORT)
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
            maven("https://maven.impactdev.net/repository/development/") {
                name = "ImpactDev"
                content { includeGroup("com.cobblemon") }
            }
            maven("https://api.modrinth.com/maven") {
                name = "Modrinth"
                content { includeGroup("maven.modrinth") }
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
        AddonTests.configure(this)
        AddonFile.configure(this, addon.addonFile)
        configureLang(addon.lang)
        configureArtifact(versions, updates)
        configureRuns(loom, versions, hotswap)
        configureCells(cells, versions, runs)
        configureUpdates(updates)
    }

    /**
     * Adds the `addonRuntime` configuration, the prepare task of each selected cell and `addonStop`, and points
     * `addonReload` at the cells. It reads the cells at configuration time only, and gives the tasks what they need as
     * inputs, so that a reused configuration cache still targets the right cell.
     *
     * @param cells the selected cells
     * @param versions the versions of the runs
     * @param runs the `addonRuns { }` extension, or `null` if the build does not apply the settings plugin
     */
    private fun Project.configureCells(cells: Set<Cell>, versions: AddonVersions, runs: AddonRunsExtension?) {
        val addonRuntime = configurations.create(ADDON_RUNTIME) {
            isTransitive = false
            isCanBeConsumed = false
            isCanBeResolved = true
            description = "The addons that this addon depends on. Each prepare task installs them into config/atlantis/trident of its server."
        }
        val classPathModules = provider {
            val runtime = setOf(JavaPlugin.RUNTIME_CLASSPATH_CONFIGURATION_NAME, "${ADDON_RUN}RuntimeClasspath")
            configurations.filter { it.name in runtime || MOD_CONFIGURATION.matches(it.name) }
                .flatMap { it.allDependencies }
                .mapNotNull { IntegrationArtifacts.moduleOfNotation(it) }
                .toSet()
        }
        val prepares = cells.map { cell -> PrepareAddonRun.register(this, cell, versions, runs, classPathModules, addonRuntime) }
        prepares.forEachIndexed { index, prepare ->
            prepare.configure { mustRunAfter(prepares.take(index)) }
        }

        val cellIds = cells.map { it.id }.toSet()
        val activeRun = layout.buildDirectory.file(RunFolders.ACTIVE_RUN)
        tasks.register<AddonStop>("addonStop") {
            group = "addon"
            description = "Stops the server of the active cell, or of the cell named with --cell, over RCON."
            projectDirectory.set(layout.projectDirectory)
            this.cells.set(cellIds)
            this.activeRun.set(activeRun)
            legacyServerProperties.set(layout.projectDirectory.dir(SERVER_RUN_DIR).file(SERVER_PROPERTIES))
        }

        tasks.named<AddonReload>("addonReload") {
            projectDirectory.set(layout.projectDirectory)
            this.cells.set(cellIds)
            this.activeRun.set(activeRun)

            if (cells.any { it.loadsAddonJar }) {
                dependsOn(JavaPlugin.JAR_TASK_NAME)
            }
        }
    }

    /**
     * Registers `generateLangClass` with the `id` of `src/main/resources/addon.json` as the mod ID. The task reads the
     * ID only when it runs, and fails if the ID is missing and the addon has a lang file.
     *
     * @param lang the settings of the lang class
     */
    private fun Project.configureLang(lang: LangExtension) {
        LangPlugin.applyConventions(this, lang)
        val id = providers.fileContents(layout.projectDirectory.file("src/main/resources/$ADDON_JSON")).asText
            .map { text -> ((JsonSlurper().parseText(text) as? Map<*, *>)?.get("id") as? String).orEmpty() }
        lang.modId.set(id)
        lang.modId.disallowChanges()
        registerLangClass(lang.modId, lang.packageName, lang.className).configure {
            modIdSetting.set("an \"id\" in src/main/resources/$ADDON_JSON")
            packageNameSetting.set("addon { lang { packageName = ... } }")
        }
    }

    /**
     * Expands the tokens in `addon.json`, checks it, and makes the jar Mojang-named.
     *
     * @param versions the versions that the addon builds against
     * @param updates the settings of the addon's update JSON
     */
    private fun Project.configureArtifact(versions: AddonVersions, updates: AddonUpdatesExtension) {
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
            filesMatching(ADDON_JSON) {
                filter { line -> tokens.get().entries.fold(line) { expanded, (key, value) -> expanded.replace("\${$key}", value) } }
            }
            doLast {
                checkAddonJson(destinationDir.resolve(ADDON_JSON), updatesUrl.orNull, logger)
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
     * Adds the addon Server and addon Client runs and the `addonReload` task. The addon Server run gets the addon's
     * output folders after evaluation, so that folders that other plugins add later, such as Kotlin's, are included.
     *
     * @param loom the Loom extension of the project
     * @param versions the versions that the addon builds against
     * @param hotswap the hotswap settings of the addon Server run
     */
    private fun Project.configureRuns(loom: LoomGradleExtensionAPI, versions: AddonVersions, hotswap: AddonHotswapExtension) {
        val sourceSets = extensions.getByType<SourceSetContainer>()
        val main = sourceSets.getByName("main")
        val addonRun = sourceSets.create(ADDON_RUN)
        configurations.named(addonRun.runtimeClasspathConfigurationName) {
            extendsFrom(configurations.getByName(main.runtimeClasspathConfigurationName))
        }

        val serverDir = layout.projectDirectory.dir(SERVER_RUN_DIR)
        val clientDir = layout.projectDirectory.dir(CLIENT_RUN_DIR)
        val prepareAddonRun = tasks.register("prepareAddonRun") {
            group = "addon"
            description = "Accepts the EULA, turns off online mode so the addon Client can join, turns on RCON for addonReload in the addon Server run, and skips the first-run screens of the addon Client."
            val eula = serverDir.file("eula.txt").asFile
            val properties = serverDir.file(SERVER_PROPERTIES).asFile
            val client = clientDir.asFile
            val rcon = hotswap.enabled
            val rconPort = hotswap.rconPort
            outputs.files(eula, properties)
            outputs.upToDateWhen { false }
            doLast {
                PrepareAddonRun.writeClientOptions(client)
                serverDir.asFile.mkdirs()
                eula.writeText("eula=true\n")
                val existing = if (properties.isFile) properties.readLines() else emptyList()
                val managed = if (rcon.get()) listOf(ONLINE_MODE, AddonReload.ENABLE_RCON, AddonReload.RCON_PORT, AddonReload.RCON_PASSWORD) else listOf(ONLINE_MODE)
                val added = mutableListOf("$ONLINE_MODE=false")
                if (rcon.get()) {
                    val password = existing.firstOrNull { it.startsWith("${AddonReload.RCON_PASSWORD}=") }?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() } ?: generatePassword()
                    added += listOf("${AddonReload.ENABLE_RCON}=true", "${AddonReload.RCON_PORT}=${rconPort.get()}", "${AddonReload.RCON_PASSWORD}=$password")
                }

                val lines = existing.filterNot { line -> managed.any { line.startsWith("$it=") } }
                properties.writeText((lines + added).joinToString("\n", postfix = "\n"))
            }
        }
        tasks.named(addonRun.classesTaskName) {
            dependsOn(main.classesTaskName, prepareAddonRun)
            val outputDirs = provider { addonRun.output.classesDirs.files + listOfNotNull(addonRun.output.resourcesDir) }
            doLast {
                outputDirs.get().forEach { it.mkdirs() }
            }
        }

        val addonPaths = provider {
            (main.output.classesDirs.files + listOfNotNull(main.output.resourcesDir)).joinToString(File.pathSeparator) { it.absolutePath }
        }
        loom.runs.named("client") {
            client()
            configName = "Addon Client"
            source(addonRun)
            runDir(CLIENT_RUN_DIR)
            ideConfigGenerated(true)
            programArgs("--quickPlayMultiplayer", "${AddonReload.HOST}:${serverPort(serverDir.file(SERVER_PROPERTIES).asFile)}")
        }

        loom.runs.named("server") {
            server()
            configName = "Addon Server"
            source(addonRun)
            runDir(SERVER_RUN_DIR)
            ideConfigGenerated(true)
            programArg("nogui")
        }

        val processResources = tasks.named<ProcessResources>("processResources")
        tasks.register<AddonReload>("addonReload") {
            group = "addon"
            description = "Compiles the addon and asks the server of the active cell, or of the cell named with --cell, to reload it over RCON."
            dependsOn(main.classesTaskName)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(ADDON_JSON) }))
            serverProperties.set(serverDir.file(SERVER_PROPERTIES))
            action.convention("reload")
            force.convention(false)
        }

        afterEvaluate {
            loom.runs.named("server") {
                vmArg("-D$DEV_PROPERTY=${addonPaths.get()}")
            }
            configureHotswap(loom, versions, hotswap, addonRun)
        }
    }

    /**
     * Adds the hotswap arguments to the addon Server run, and the JetBrains Runtime toolchain to its Gradle task if
     * [AddonHotswapExtension.jbr] is set. It runs after evaluation, so that Loom has remapped the mod dependencies and
     * the build script has configured the extension.
     *
     * @param loom the Loom extension of the project
     * @param versions the versions that the addon builds against
     * @param hotswap the hotswap settings of the addon Server run
     * @param addonRun the source set of the runs
     */
    private fun Project.configureHotswap(loom: LoomGradleExtensionAPI, versions: AddonVersions, hotswap: AddonHotswapExtension, addonRun: SourceSet) {
        if (!hotswap.enabled.get()) {
            return
        }

        val jbr = hotswap.jbr.get()
        val agent = findAgentJar(addonRun)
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
     * @param addonRun the source set of the runs
     * @return the jar, or `null` if it is missing or has no agent
     */
    private fun Project.findAgentJar(addonRun: SourceSet): File? {
        val jar = runCatching { configurations.getByName(addonRun.runtimeClasspathConfigurationName).files }
            .onFailure { logger.warn("Can't resolve the addon Server classpath to find Atlantis' agent: ${it.message}") }
            .getOrNull()
            ?.firstOrNull { it.isFile && it.name.startsWith(ATLANTIS_FABRIC) && it.name.endsWith(".jar") }
        if (jar == null) {
            logger.warn("Can't find $ATLANTIS_FABRIC on the addon Server classpath, so the run doesn't load Atlantis' agent and can't hotswap")
            return null
        }

        val premain = runCatching { JarFile(jar).use { it.manifest?.mainAttributes?.getValue(PREMAIN_CLASS) } }.getOrNull()
        if (premain == null) {
            logger.warn("${jar.name} has no $PREMAIN_CLASS, so the addon Server run can't load Atlantis' agent. Use a newer Atlantis to hotswap")
            return null
        }

        return jar
    }

    /**
     * Adds the `generateUpdateJson` and `uploadUpdateJson` tasks.
     *
     * @param settings the settings of the addon's update JSON
     */
    private fun Project.configureUpdates(settings: AddonUpdatesExtension) {
        val processResources = tasks.named<ProcessResources>("processResources")
        val addonVersion = provider { version.toString() }
        fun flag(name: String): Provider<Boolean> = providers.gradleProperty(name).map { it != "false" }.orElse(false)
        fun sftp(key: String, fallback: String = key): Provider<String> =
            providers.gradleProperty("addon.updates.sftp.$key").orElse(providers.gradleProperty("waterdude.sftp.$fallback"))

        val generate = tasks.register<GenerateUpdateJson>("generateUpdateJson") {
            group = "addon"
            description = "Merges this version into the addon's update JSON and writes it to build/addon/updates."
            dependsOn(processResources)
            url.set(settings.url)
            metadata.set(layout.file(processResources.map { it.destinationDir.resolve(ADDON_JSON) }))
            version.set(addonVersion)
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
            group = "addon"
            description = "Uploads the addon's update JSON over SFTP."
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
     * Reads the server port of the addon Server run.
     *
     * @param properties the `server.properties` file of the run
     * @return the port, or the default port if the file does not set one
     */
    private fun serverPort(properties: File): String {
        val port = if (properties.isFile) properties.readLines().firstOrNull { it.startsWith("server-port=") }?.substringAfter('=')?.trim() else null
        return port?.takeIf { it.isNotEmpty() } ?: DEFAULT_PORT
    }

    /**
     * Checks the processed `addon.json`.
     *
     * @param file the processed `addon.json`
     * @param updatesUrl the URL set in `addon { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the file is missing or invalid
     */
    private fun checkAddonJson(file: File, updatesUrl: String?, logger: Logger) {
        if (!file.isFile) {
            throw GradleException("Addons need a $ADDON_JSON in src/main/resources, see https://waterdu.de/atlantis/schemas/addon.schema.json")
        }

        val metadata = JsonSlurper().parse(file) as? Map<*, *> ?: throw GradleException("$ADDON_JSON must be a JSON object")
        val id = metadata["id"] as? String
        if (id == null || !ID.matches(id)) {
            throw GradleException("$ADDON_JSON has invalid id '$id', IDs may only contain [a-z0-9_.-]")
        }

        if (metadata["version"] !is String) {
            throw GradleException("$ADDON_JSON is missing a version")
        }

        checkUpdatesUrl(metadata[UPDATES_URL], updatesUrl, logger)

        val mixins = metadata["mixins"] ?: return
        if (mixins !is List<*> || mixins.any { it !is String }) {
            throw GradleException("$ADDON_JSON has invalid mixins, they must be a list of mixin config paths")
        }

        mixins.filterIsInstance<String>().filterNot { file.resolveSibling(it).isFile }.takeIf { it.isNotEmpty() }?.let { missing ->
            throw GradleException("$ADDON_JSON lists mixin configs that aren't in src/main/resources: ${missing.joinToString()}")
        }
    }

    /**
     * Checks the `updates_url` of `addon.json` and warns if it does not agree with the extension.
     *
     * @param value the value of `updates_url` in `addon.json`, or `null` if it is missing
     * @param expected the URL set in `addon { updates { url } }`, or `null` if it is not set
     * @param logger the logger to warn with
     * @throws GradleException if the value is not an HTTP or HTTPS URL
     */
    private fun checkUpdatesUrl(value: Any?, expected: String?, logger: Logger) {
        if (value == null) {
            if (expected != null) {
                logger.warn("addon.updates.url is set, but $ADDON_JSON has no $UPDATES_URL, so Atlantis can't check the addon for updates. Add \"$UPDATES_URL\": \"\${$UPDATES_URL_TOKEN}\"")
            }
            return
        }

        if (value !is String) {
            throw GradleException("$ADDON_JSON has invalid $UPDATES_URL, it must be a URL string")
        }

        if ("\${$UPDATES_URL_TOKEN}" in value) {
            throw GradleException("$ADDON_JSON uses \${$UPDATES_URL_TOKEN}, but addon.updates.url isn't set")
        }

        val uri = runCatching { URI(value) }.getOrNull()
        if (uri == null || uri.scheme !in HTTP_SCHEMES || uri.host == null) {
            throw GradleException("$ADDON_JSON has invalid $UPDATES_URL '$value', it must be an http or https URL")
        }

        if (expected != null && expected != value) {
            logger.warn("$ADDON_JSON has $UPDATES_URL '$value', but addon.updates.url is '$expected'. generateUpdateJson reads and writes the file at addon.updates.url")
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
        const val ADDON_JSON = "addon.json"
        const val UPDATES_URL = "updates_url"
        const val UPDATES_URL_TOKEN = "updatesUrl"
        const val UPDATES_DIR = "addon/updates"
        const val ADDON_RUN = "addonRun"
        const val SERVER_RUN_DIR = "run/server"
        const val CLIENT_RUN_DIR = "run/client"
        const val SERVER_PROPERTIES = "server.properties"
        const val ONLINE_MODE = "online-mode"
        const val DEFAULT_PORT = "25565"
        const val DEV_PROPERTY = "atlantis.trident.dev"
        const val ADDON_RUNTIME = "addonRuntime"
        val MOD_CONFIGURATION = Regex("(addonRunM|m)od(Implementation|Api|RuntimeOnly|LocalRuntime)")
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
 * @param versions the versions that the addon builds against
 */
internal fun Project.addAtlantisCommon(versions: AddonVersions) {
    val common = "${versions.group}:atlantis-common:${versions.atlantisArtifact}"
    dependencies.add("modCompileOnly", common)
    dependencies.add("annotationProcessor", common)
}
