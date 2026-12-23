package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import de.waterdu.atlantis.addon.gradle.remote.ArclightInstaller
import de.waterdu.atlantis.addon.gradle.remote.Downloads
import de.waterdu.atlantis.addon.gradle.remote.ManagedInstall
import de.waterdu.atlantis.addon.gradle.remote.PrivateFiles
import de.waterdu.atlantis.addon.gradle.remote.RunFiles
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.Dependency
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.UntrackedTask
import java.io.File
import java.security.SecureRandom
import java.util.HexFormat

/**
 * Prepares the game folders of a cell, `run/<cell>/server` and the cell's client folder, before its runs start.
 *
 * In the server folder it writes `eula.txt` and sets these keys of `server.properties`, and keeps the other lines:
 * `online-mode=false`, so that the dev client can join, the `server-ip` and the cell's ports from [RunNetwork], and RCON
 * with a password that it keeps from the last prepare. Only the owner can read and write the file, because it holds the
 * RCON password. It installs the cell's mods into `mods`, its Bukkit plugins into `plugins` and the addons that this
 * addon depends on into `config/atlantis/trident`. For an Arclight cell, it downloads the Arclight server jar into the
 * plugin's cache and seeds its loader installer in the server folder ([ArclightInstaller.seed]), so that Arclight's
 * first launch does not need its own mirror. In the client folder it installs the client's mods, and the addons that
 * this addon depends on into `config/atlantis/trident`, because the client loads the addon too. It also sets the
 * first-run options in `options.txt`, so that no onboarding screen blocks quick play: [ALWAYS_OPTIONS] at each prepare,
 * and [DEFAULT_OPTIONS] only where the file does not set them. Each game folder lists what the task installed in its
 * `.atlantis-managed`, so the next prepare removes only those files. It never changes the active run: only a server run
 * does that, through [RecordActiveRun].
 *
 * Each game folder is written under its lock ([ManagedInstall.withLock]), so prepares of two cells that share a client
 * folder, in one build or in two, do not mix their writes. In one build, the prepare tasks also run one after the other,
 * in the order of [Cell.valid].
 *
 * The task always runs, because the runs change the folders.
 */
@UntrackedTask(because = "it writes game folders that the runs also change")
abstract class PrepareAddonRun : DefaultTask() {

    /**
     * The ID of the cell.
     */
    @get:Input
    abstract val cellId: Property<String>

    /**
     * The server folder of the cell.
     */
    @get:Internal
    abstract val serverDirectory: DirectoryProperty

    /**
     * The client folder of the cell, which cells with the same client share.
     */
    @get:Internal
    abstract val clientDirectory: DirectoryProperty

    /**
     * The server port of the cell.
     */
    @get:Input
    abstract val serverPort: Property<Int>

    /**
     * The RCON port of the cell.
     */
    @get:Input
    abstract val rconPort: Property<Int>

    /**
     * The `server-ip` of the server, or an empty string to bind all addresses. Defaults to `127.0.0.1`.
     */
    @get:Input
    abstract val serverIp: Property<String>

    /**
     * The mods of the server.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val serverMods: ConfigurableFileCollection

    /**
     * The Bukkit plugins of the server.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val serverPlugins: ConfigurableFileCollection

    /**
     * The mods of the client.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val clientMods: ConfigurableFileCollection

    /**
     * The addons that this addon depends on, for Trident's folder of the server and of the client.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val addonRuntime: ConfigurableFileCollection

    /**
     * The files that the task downloads into [downloadCache] and installs. It checks the SHA-256 of each one that has one.
     */
    @get:Input
    abstract val downloads: ListProperty<RunDownload>

    /**
     * The local files that Gradle properties set in place of downloads, by the name of the property, such as
     * `addon.pixelmon.jar`. The file of `addon.arclight.jar` replaces the download of [arclight].
     */
    @get:Internal
    abstract val overrides: MapProperty<String, File>

    /**
     * The folder that keeps downloads between builds.
     */
    @get:Internal
    abstract val downloadCache: DirectoryProperty

    /**
     * Whether the server gets Fabric Loader's dependency override for Cobblemon, from
     * [IntegrationArtifacts.needsFabricLoaderOverride]. Defaults to `false`.
     */
    @get:Input
    abstract val fabricLoaderOverride: Property<Boolean>

    /**
     * The Arclight server jar of the cell, from [IntegrationArtifacts.arclight], or no value if the cell is not an
     * Arclight cell.
     */
    @get:Input
    @get:Optional
    abstract val arclight: Property<ArclightDownload>

    /**
     * Whether the files of [downloadCache] are installed as hard links, with a copy where a link is not possible.
     * Defaults to `true`, because Pixelmon alone is 401 MB. Every other file is copied, because its source can change in
     * place, such as a jar in `~/.m2` that a local publish writes again (see [ManagedInstall.install]).
     */
    @get:Input
    abstract val linkFiles: Property<Boolean>

    init {
        downloads.convention(emptyList())
        fabricLoaderOverride.convention(false)
        linkFiles.convention(true)
        serverIp.convention(RunNetwork.LOOPBACK)
    }

    /**
     * Writes the game folders.
     *
     * @throws GradleException if a file of [overrides] does not exist, a download fails, two installed files have the same
     *     name, a config file of the server is invalid, or the seeded installer of Arclight has the wrong SHA-1
     */
    @TaskAction
    fun prepare() {
        overrides.get().forEach { (property, file) ->
            if (!file.isFile) {
                throw GradleException("The Gradle property $property names ${file.path}, which does not exist.")
            }

            logger.lifecycle("Using ${file.path} of the Gradle property $property without a check of its SHA-256.")
        }

        val cache = downloadCache.get().asFile
        val linkFrom = if (linkFiles.get()) cache else null
        val downloaded = downloads.get().map { download ->
            download to fromCache(download.url, download.fileName, download.sha256, download.overrideProperty)
        }

        /**
         * Gives the downloaded files of a folder of a side.
         *
         * @param side the side
         * @param folder the folder of the game folder
         * @return the files
         */
        fun downloadedFor(side: Side, folder: String) = downloaded.filter { (download, _) -> download.side == side && download.folder == folder }.map { it.second }

        val server = serverDirectory.get().asFile
        val folders = mapOf(
            MODS to serverMods.files + downloadedFor(Side.SERVER, MODS),
            PLUGINS to serverPlugins.files + downloadedFor(Side.SERVER, PLUGINS),
            TRIDENT to addonRuntime.files
        )
        ManagedInstall.withLock(server) {
            ManagedInstall.install(server, folders, linkFrom)
            server.resolve("eula.txt").writeText("eula=true\n")
            writeServerProperties(server.resolve(RunFolders.SERVER_PROPERTIES), serverPort.get(), rconPort.get(), serverIp.get(), logger::warn)

            if (fabricLoaderOverride.get()) {
                writeFabricLoaderOverride(server.resolve(FABRIC_LOADER_DEPENDENCIES))
            }

            arclight.orNull?.let { jar ->
                val file = overrides.get()[IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY]
                    ?: fromCache(jar.url, jar.fileName, jar.sha256, IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY)
                ArclightInstaller.seed(file, server, jar.loader)
            }
        }

        val client = clientDirectory.get().asFile
        ManagedInstall.withLock(client) {
            ManagedInstall.install(client, mapOf(MODS to clientMods.files + downloadedFor(Side.CLIENT, MODS), TRIDENT to addonRuntime.files), linkFrom)
            writeClientOptions(client)
        }

        logger.info("Prepared the cell ${cellId.get()} in ${server.path} and ${client.path}")
    }

    /**
     * Gives a file from [downloadCache], and downloads it first if it is missing or has the wrong SHA-256. A file without
     * an expected SHA-256 gives one log line, because the author chose its version.
     *
     * @param url the URL of the file
     * @param fileName the name of the file in the cache
     * @param sha256 the expected SHA-256, or `null` if it is not known
     * @param property the Gradle property that sets a local file in place of the download
     * @return the file
     * @throws GradleException if the download fails
     */
    private fun fromCache(url: String, fileName: String, sha256: String?, property: String): File {
        if (sha256 == null) {
            logger.lifecycle("Using $fileName without a check of its SHA-256, because Atlantis knows only that of its default version.")
        }

        return Downloads.cached(url, downloadCache.get().asFile.resolve(fileName), sha256 = sha256, overrideProperty = property)
    }

    companion object {

        /**
         * The client options that each prepare sets: it skips the accessibility onboarding screen, which blocks quick
         * play.
         */
        val ALWAYS_OPTIONS: Map<String, String> = linkedMapOf("onboardAccessibility" to "false")

        /**
         * The client options that a prepare sets only if `options.txt` does not set them, so that the author's own
         * values stay: the narrator off, no tutorial and no multiplayer warning.
         */
        val DEFAULT_OPTIONS: Map<String, String> = linkedMapOf(
            "narrator" to "0",
            "tutorialStep" to "none",
            "skipMultiplayerWarning" to "true",
            "joinedFirstServer" to "true"
        )

        /**
         * Registers the prepare task of a cell, `prepareAddonRun<cell>`, with the cell's folders, ports, mods and
         * plugins. It reads everything at configuration time and gives it to the task as inputs. The modules on the
         * addon's run class path are read when the task graph is built, after the build script has added them.
         *
         * @param project the addon project
         * @param cell the cell
         * @param versions the versions of the runs
         * @param network the ports and the server address of the runs
         * @param runs the `addonRuns { }` extension, or `null` if the build does not apply the settings plugin
         * @param classPathModules gives the modules on the run class path of a side, as `group:name`
         * @param addonRuntime the `addonRuntime` configuration
         * @return the task
         */
        fun register(
            project: Project,
            cell: Cell,
            versions: AddonVersions,
            network: RunNetwork,
            runs: AddonRunsExtension?,
            classPathModules: (Side) -> Provider<Set<String>>,
            addonRuntime: Configuration
        ): TaskProvider<PrepareAddonRun> {
            val localJars = IntegrationArtifacts.JAR_PROPERTIES.mapNotNull { property -> localJar(project, property)?.let { property to it } }.toMap()
            val extraMods = runs?.extraModsOf(cell).orEmpty()
            val extraPlugins = runs?.extraPluginsOf(cell).orEmpty()
            IntegrationArtifacts.ownModules(cell, extraMods, versions).forEach { (notation, property) ->
                project.logger.warn("The cell ${cell.displayName} does not install the extra mod $notation, because it installs ${IntegrationArtifacts.moduleOfNotation(notation)} itself. Set the Gradle property $property to change its version.")
            }

            /**
             * Gives the artifacts of a side of the cell.
             *
             * @param side the side
             * @param modules the modules on the run class path of the side, as `group:name`
             * @return the artifacts
             */
            fun artifactsOf(side: Side, modules: Set<String>) = IntegrationArtifacts.of(cell, side, versions, localJars, extraMods, extraPlugins, modules)

            val known = Side.entries.associateWith { artifactsOf(it, emptySet()) }
            val downloads = known.flatMap { (side, artifacts) ->
                artifacts.mods.downloads(side, MODS) + artifacts.plugins.downloads(side, PLUGINS)
            }

            /**
             * Registers the configuration of the modules of a folder of a side, and gives it with the local files of
             * that folder.
             *
             * @param side the side
             * @param folder the folder of the game folder
             * @param select gives the artifacts of the folder
             * @return the configuration and the local files, for a file collection
             */
            fun sources(side: Side, folder: String, select: (CellArtifacts) -> List<RunArtifact>): List<Any> {
                val name = "addonRun${cell.taskSuffix}${side.name.lowercase().replaceFirstChar(Char::uppercaseChar)}${folder.replaceFirstChar(Char::uppercaseChar)}"
                val configuration = project.configurations.register(name) {
                    isTransitive = false
                    isCanBeConsumed = false
                    isCanBeResolved = true
                    description = "The $folder from repositories that the ${side.name.lowercase()} of the cell ${cell.displayName} installs."
                    dependencies.addAllLater(classPathModules(side).map { modules ->
                        select(artifactsOf(side, modules)).mapNotNull { dependencyOf(project, it) }
                    })
                }
                val local = select(known.getValue(side)).mapNotNull { fileOf(it) }
                return listOf(configuration) + local
            }

            return project.tasks.register(RunNames.prepareTask(cell), PrepareAddonRun::class.java) {
                group = "addon"
                description = "Prepares the server and client folders of the cell ${cell.displayName}: EULA, ports, RCON, mods and plugins."
                cellId.set(cell.id)
                serverDirectory.set(project.layout.projectDirectory.dir(RunFolders.server(cell)))
                clientDirectory.set(project.layout.projectDirectory.dir(RunFolders.client(cell)))
                serverPort.set(network.serverPort(cell))
                rconPort.set(network.rconPort(cell))
                serverIp.set(network.serverIp)
                serverMods.from(sources(Side.SERVER, MODS) { it.mods })
                serverPlugins.from(sources(Side.SERVER, PLUGINS) { it.plugins })
                clientMods.from(sources(Side.CLIENT, MODS) { it.mods })
                this.addonRuntime.from(addonRuntime)
                this.downloads.set(downloads)
                downloadCache.set(downloadCache(project))
                fabricLoaderOverride.set(IntegrationArtifacts.needsFabricLoaderOverride(cell))
                arclight.set(IntegrationArtifacts.arclight(cell, versions))

                known.values.flatMap { it.mods + it.plugins }.filterIsInstance<RunArtifact.Local>().forEach { overrides.put(it.property, it.file) }

                if (cell.platform.isArclight) {
                    localJar(project, IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY)?.let { overrides.put(IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY, it) }
                }
            }
        }

        /**
         * Gives the folder where the prepare tasks keep their downloads between builds, in the Gradle home.
         *
         * @param project the addon project
         * @return the folder
         */
        fun downloadCache(project: Project): File = project.gradle.gradleUserHomeDir.resolve(RunFiles.CACHE)

        /**
         * Gives the local file that a Gradle property sets in place of a download.
         *
         * @param project the addon project
         * @param property the name of the Gradle property, whose value is a path relative to the root project
         * @return the file, or `null` if the property is not set
         */
        private fun localJar(project: Project, property: String): File? = project.providers.gradleProperty(property).orNull?.let { project.rootDir.resolve(it) }

        /**
         * Gives the Arclight server jar that the runs start: the local file of `addon.arclight.jar`, or the file in the
         * download cache.
         *
         * @param project the addon project
         * @param download the Arclight jar of the cell
         * @return the jar, which the prepare task downloads if it is in the cache and missing
         */
        fun arclightJar(project: Project, download: ArclightDownload): File =
            localJar(project, IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY) ?: downloadCache(project).resolve(download.fileName)

        /**
         * Writes the first-run options into the `options.txt` of a client folder: [ALWAYS_OPTIONS], and the keys of
         * [DEFAULT_OPTIONS] that the file does not set. It keeps the other lines.
         *
         * @param client the client folder
         */
        fun writeClientOptions(client: File) {
            client.mkdirs()
            val file = client.resolve("options.txt")
            val existing = if (file.isFile) file.readLines() else emptyList()
            val keys = existing.map { it.substringBefore(':').trim() }.toSet()
            val lines = merge(existing, ALWAYS_OPTIONS + DEFAULT_OPTIONS.filterKeys { it !in keys }, ':')
            file.writeText(lines.joinToString("\n", postfix = "\n"))
        }

        /**
         * Sets the server keys of the cell in a `server.properties`, and keeps its other lines and its RCON password.
         * On a drive with POSIX permissions, only the owner can read and write the file, because it holds the RCON
         * password.
         *
         * @param file the file
         * @param port the server port
         * @param rconPort the RCON port
         * @param serverIp the `server-ip` of the server, or an empty string to bind all addresses
         * @param warn gets a warning if the permissions of the file cannot be set
         */
        internal fun writeServerProperties(file: File, port: Int, rconPort: Int, serverIp: String, warn: (String) -> Unit) {
            val existing = if (file.isFile) file.readLines() else emptyList()
            val password = existing.firstOrNull { it.substringBefore('=').trim() == RunTarget.RCON_PASSWORD }
                ?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() } ?: generatePassword()
            val values = linkedMapOf(
                "online-mode" to "false",
                RunTarget.SERVER_IP to serverIp,
                "server-port" to port.toString(),
                RunTarget.ENABLE_RCON to "true",
                RunTarget.RCON_PORT to rconPort.toString(),
                RunTarget.RCON_PASSWORD to password
            )
            file.parentFile.mkdirs()
            PrivateFiles.ownerOnly(file.toPath(), warn)
            file.writeText(merge(existing, values, '=').joinToString("\n", postfix = "\n"))
        }

        /**
         * Adds Fabric Loader's dependency override for Cobblemon to `config/fabric_loader_dependencies.json`, and keeps
         * the other overrides of the file.
         *
         * @param file the file
         * @throws GradleException if the file is not a JSON object
         */
        internal fun writeFabricLoaderOverride(file: File) {
            val json = LinkedHashMap<Any?, Any?>()
            if (file.isFile) {
                json.putAll(JsonSlurper().parse(file) as? Map<*, *> ?: throw GradleException("${file.path} is not a JSON object. Correct it or delete it."))
            }

            val overrides = LinkedHashMap<Any?, Any?>((json["overrides"] as? Map<*, *>).orEmpty())
            overrides["cobblemon"] = mapOf("-depends" to mapOf("fabricloader" to ""))
            json["version"] = 1
            json["overrides"] = overrides
            file.parentFile.mkdirs()
            file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(json)) + "\n")
        }

        /**
         * Sets keys in the lines of a `key<separator>value` file. A key that has a line gets its value in that line; the
         * other keys are added at the end.
         *
         * @param lines the lines
         * @param values the values, by key
         * @param separator the separator of key and value
         * @return the new lines
         */
        private fun merge(lines: List<String>, values: Map<String, String>, separator: Char): List<String> {
            val result = lines.toMutableList()
            for ((key, value) in values) {
                val index = result.indexOfFirst { it.substringBefore(separator).trim() == key }
                if (index < 0) {
                    result += "$key$separator$value"
                } else {
                    result[index] = "$key$separator$value"
                }
            }

            return result
        }

        /**
         * Gives the downloads of a list of artifacts.
         *
         * @param side the side whose game folder gets them
         * @param folder the folder of the game folder
         * @return the downloads
         */
        private fun List<RunArtifact>.downloads(side: Side, folder: String): List<RunDownload> =
            filterIsInstance<RunArtifact.Download>().map { RunDownload(it.url, it.fileName, side, folder, it.overrideProperty, it.sha256) }

        /**
         * Gives the dependency of an artifact that Gradle resolves.
         *
         * @param project the addon project
         * @param artifact the artifact
         * @return the dependency, or `null` if the artifact is a file or a download
         */
        private fun dependencyOf(project: Project, artifact: RunArtifact): Dependency? = when (artifact) {
            is RunArtifact.Module -> project.dependencies.create(artifact.notation)
            is RunArtifact.Extra -> if (isDependency(artifact.notation)) project.dependencies.create(artifact.notation) else null
            is RunArtifact.Download, is RunArtifact.Local -> null
        }

        /**
         * Gives the file notation of an artifact that is not resolved by Gradle.
         *
         * @param artifact the artifact
         * @return the notation for a file collection, or `null` if Gradle resolves the artifact or the task downloads it
         */
        private fun fileOf(artifact: RunArtifact): Any? = when (artifact) {
            is RunArtifact.Local -> artifact.file
            is RunArtifact.Extra -> if (isDependency(artifact.notation)) null else artifact.notation
            is RunArtifact.Module, is RunArtifact.Download -> null
        }

        /**
         * Whether a notation of `addonRuns { }` names a dependency, not a file.
         *
         * @param notation the notation
         * @return `true` for a string, a map or a dependency
         */
        private fun isDependency(notation: Any): Boolean = notation is CharSequence || notation is Map<*, *> || notation is Dependency

        /**
         * Generates a random RCON password.
         *
         * @return the password, as hexadecimal digits
         */
        private fun generatePassword(): String = HexFormat.of().formatHex(ByteArray(PASSWORD_BYTES).also(SecureRandom()::nextBytes))

        private const val MODS = "mods"
        private const val PLUGINS = "plugins"
        private const val TRIDENT = "config/atlantis/trident"
        private const val FABRIC_LOADER_DEPENDENCIES = "config/fabric_loader_dependencies.json"
        private const val PASSWORD_BYTES = 16
    }
}
