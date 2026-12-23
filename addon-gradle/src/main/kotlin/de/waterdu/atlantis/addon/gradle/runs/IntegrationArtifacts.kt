package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import de.waterdu.atlantis.addon.gradle.remote.ArclightInstaller
import de.waterdu.atlantis.addon.gradle.remote.RunFile
import de.waterdu.atlantis.addon.gradle.remote.RunFiles
import org.gradle.api.artifacts.ModuleDependency
import java.io.File
import java.io.Serializable

/**
 * A side of a cell: its server or its client.
 */
enum class Side {

    /**
     * The server of the cell.
     */
    SERVER,

    /**
     * The client that joins the server of the cell.
     */
    CLIENT
}

/**
 * How a run starts the game. It decides which mods the run gets from its class path and which go into its `mods` folder.
 */
enum class RunRuntime {

    /**
     * A Loom dev run in the addon project, on Mojang names. Atlantis and Fabric API come from the addon's run class
     * path, so only other mods go into `mods`.
     */
    FABRIC_DEV,

    /**
     * A Loom production run in the addon project, on intermediary names. Every mod goes into `mods` as it is shipped.
     */
    FABRIC_PRODUCTION,

    /**
     * A ModDevGradle run in the hidden NeoForge project. Atlantis loads as the universal jar from `mods`.
     */
    NEOFORGE,

    /**
     * An installed Arclight server. Mods go into `mods` and Bukkit plugins into `plugins`.
     */
    ARCLIGHT;

    /**
     * Whether the run puts the addon's run class path on its own class path, so that a mod there must not go into
     * `mods` too.
     */
    val usesAddonClassPath: Boolean
        get() = this == FABRIC_DEV
}

/**
 * A mod or plugin that a run installs.
 */
sealed interface RunArtifact {

    /**
     * A module from a Maven repository.
     *
     * @property notation the module, as `group:name:version`
     */
    data class Module(val notation: String) : RunArtifact

    /**
     * A file that the prepare task downloads into the plugin's cache, because no Maven repository has it.
     *
     * @property url the URL of the file
     * @property fileName the name of the file in the cache and in the game folder
     * @property overrideProperty the Gradle property that sets a local file in place of the download
     * @property sha256 the expected SHA-256 of the file, or `null` if the author overrides its version
     */
    data class Download(val url: String, val fileName: String, val overrideProperty: String, val sha256: String?) : RunArtifact

    /**
     * A local file, such as the Pixelmon jar of `addon.pixelmon.jar`.
     *
     * @property file the file
     * @property property the Gradle property that names the file
     */
    data class Local(val file: File, val property: String) : RunArtifact

    /**
     * An extra mod or plugin of `addonRuns { }`.
     *
     * @property notation the dependency notation or file
     */
    data class Extra(val notation: Any) : RunArtifact
}

/**
 * The mods and plugins of one side of a cell.
 *
 * @property mods the mods, for the `mods` folder
 * @property plugins the Bukkit plugins, for the `plugins` folder of an Arclight server
 */
data class CellArtifacts(val mods: List<RunArtifact>, val plugins: List<RunArtifact>)

/**
 * A download of a prepare task, with the folder of the game folder that it goes into.
 *
 * @property url the URL of the file
 * @property fileName the name of the file in the cache and in the game folder
 * @property side the side whose game folder gets the file
 * @property folder the folder in the game folder, `mods` or `plugins`
 * @property overrideProperty the Gradle property that sets a local file in place of the download
 * @property sha256 the expected SHA-256 of the file, or `null` if the author overrides its version
 */
data class RunDownload(val url: String, val fileName: String, val side: Side, val folder: String, val overrideProperty: String, val sha256: String?) : Serializable

/**
 * The Arclight server jar of an Arclight cell, which the prepare task downloads into the plugin's cache. The server
 * run starts it from there, or starts the local jar of [IntegrationArtifacts.ARCLIGHT_JAR_PROPERTY].
 *
 * @property url the URL of the jar
 * @property fileName the name of the jar in the cache
 * @property loader the loader of the jar, `neoforge` or `fabric`, for [ArclightInstaller.seed]
 * @property sha256 the expected SHA-256 of the jar, or `null` if the author overrides its version
 */
data class ArclightDownload(val url: String, val fileName: String, val loader: String, val sha256: String?) : Serializable

/**
 * Gives the mods and plugins that each side of each cell installs:
 *
 * | Runtime | Mods | Plugins |
 * |---|---|---|
 * | Fabric dev (Fabric × None) | none from the plugin; Atlantis and Fabric API are on the class path | none |
 * | Fabric production (Fabric × Cobblemon) | the universal Atlantis jar, Fabric API, Cobblemon for Fabric | none |
 * | NeoForge | the universal Atlantis jar; Pixelmon; or Cobblemon for NeoForge and Kotlin for Forge | none |
 * | Arclight server | the universal Atlantis jar, Fabric API on Arclight Fabric, and the mods of the integration | Vault and EssentialsX for Vault |
 *
 * The client of an Arclight cell is the client of [Cell.client], so it gets the mods of that runtime. The extra mods
 * and plugins of `addonRuns { }` that match the cell come last. Only Arclight servers load plugins. A mod whose module
 * is already in the list is not added again, and in a run that uses the addon's run class path, a mod whose module is
 * on that class path is not added either, so no mod loads twice. Mods and plugins go into the game folder as they
 * are, without their dependencies. The Arclight server jar of an Arclight cell is not in the game folder: [arclight]
 * gives it.
 */
object IntegrationArtifacts {

    /**
     * The Gradle property that sets a local Pixelmon jar in place of the download.
     */
    const val PIXELMON_JAR_PROPERTY = "addon.pixelmon.jar"

    /**
     * The Gradle property that sets a local Arclight server jar in place of the download, for every Arclight cell.
     */
    const val ARCLIGHT_JAR_PROPERTY = "addon.arclight.jar"

    /**
     * The Gradle property that sets a local Vault jar in place of the download.
     */
    const val VAULT_JAR_PROPERTY = "addon.vault.jar"

    /**
     * The Gradle property that sets a local EssentialsX jar in place of the download.
     */
    const val ESSENTIALSX_JAR_PROPERTY = "addon.essentialsx.jar"

    /**
     * The Gradle properties that set a local file in place of a mod or plugin. [ARCLIGHT_JAR_PROPERTY] is not one of
     * them, because the server jar is no mod or plugin.
     */
    val JAR_PROPERTIES: List<String> = listOf(PIXELMON_JAR_PROPERTY, VAULT_JAR_PROPERTY, ESSENTIALSX_JAR_PROPERTY)

    /**
     * Gives the runtime of a side of a cell.
     *
     * @param cell the cell
     * @param side the side
     * @return the runtime
     */
    fun runtime(cell: Cell, side: Side): RunRuntime {
        val runs = if (side == Side.CLIENT) cell.client else cell
        return when (runs.platform) {
            Platform.NEOFORGE -> RunRuntime.NEOFORGE
            Platform.FABRIC -> if (runs.integration == Integration.COBBLEMON) RunRuntime.FABRIC_PRODUCTION else RunRuntime.FABRIC_DEV
            Platform.ARCLIGHT_NEOFORGE, Platform.ARCLIGHT_FABRIC -> RunRuntime.ARCLIGHT
        }
    }

    /**
     * Gives the mods and plugins of a side of a cell.
     *
     * @param cell the cell
     * @param side the side
     * @param versions the versions of the runs
     * @param localJars the local files that replace downloads, by their Gradle property of [JAR_PROPERTIES]
     * @param extraMods the extra mods of the cell, from [AddonRunsExtension.extraModsOf]
     * @param extraPlugins the extra plugins of the cell, from [AddonRunsExtension.extraPluginsOf]
     * @param classPathModules the modules on the run class path of the side, as `group:name`
     * @return the mods and plugins
     */
    fun of(
        cell: Cell,
        side: Side,
        versions: AddonVersions,
        localJars: Map<String, File> = emptyMap(),
        extraMods: List<Any> = emptyList(),
        extraPlugins: List<Any> = emptyList(),
        classPathModules: Set<String> = emptySet()
    ): CellArtifacts {
        val runtime = runtime(cell, side)
        val loader = cell.platform.loader
        val integration = if (side == Side.CLIENT) cell.client.integration else cell.integration
        val mods = mutableListOf<RunArtifact>()
        if (runtime != RunRuntime.FABRIC_DEV) {
            mods += RunArtifact.Module(universalJar(versions))
            if (loader == Platform.FABRIC) {
                mods += RunArtifact.Module("net.fabricmc.fabric-api:fabric-api:${versions.fabricApi}+${versions.minecraft}")
            }
        }

        mods += integrationMods(loader, integration, versions, localJars)
        mods += extraMods.map { RunArtifact.Extra(it) }

        val plugins = mutableListOf<RunArtifact>()
        if (side == Side.SERVER && runtime == RunRuntime.ARCLIGHT) {
            if (integration == Integration.VAULT) {
                plugins += localOrDownload(RunFiles.vault(versions.vault), VAULT_JAR_PROPERTY, versions.checksums.vault, localJars)
                plugins += localOrDownload(RunFiles.essentialsx(versions.essentialsx), ESSENTIALSX_JAR_PROPERTY, versions.checksums.essentialsx, localJars)
            }

            plugins += extraPlugins.map { RunArtifact.Extra(it) }
        }

        val skipped = if (runtime.usesAddonClassPath) classPathModules else emptySet()
        return CellArtifacts(distinct(mods, skipped), distinct(plugins, emptySet()))
    }

    /**
     * Gives the module of the universal Atlantis jar, which carries the jars of both loaders and the FML locators.
     *
     * @param versions the versions of the runs
     * @return the module, as `group:name:version`
     */
    fun universalJar(versions: AddonVersions): String = "${versions.group}:$UNIVERSAL_ARTIFACT:${versions.atlantisArtifact}"

    /**
     * Gives the file name of the universal Atlantis jar in a `mods` folder, as Gradle names the file of its module.
     *
     * @param versions the versions of the runs
     * @return the file name, for example `atlantis-10.0.0+1.21.1.jar`
     */
    fun universalJarName(versions: AddonVersions): String = "$UNIVERSAL_ARTIFACT-${versions.atlantisArtifact}.jar"

    /**
     * Gives the Arclight server jar of a cell.
     *
     * @param cell the cell
     * @param versions the versions of the runs
     * @return the jar, or `null` if the server of the cell is not an Arclight server
     */
    fun arclight(cell: Cell, versions: AddonVersions): ArclightDownload? {
        if (!cell.platform.isArclight) {
            return null
        }

        val loader = cell.platform.loader.id
        val file = RunFiles.arclight(versions.arclightRelease, versions.arclightBuild, loader, versions.minecraft)
        val sha256 = if (cell.platform.loader == Platform.FABRIC) versions.checksums.arclightFabric else versions.checksums.arclightNeoforge
        return ArclightDownload(file.url, file.fileName, loader, sha256)
    }

    /**
     * Gives the extra mods of a cell whose module the cell installs itself, on its server or its client. [of] drops
     * them, so the version of the extra mod has no effect: the Gradle property of the module sets it.
     *
     * @param cell the cell
     * @param extraMods the extra mods of the cell, from [AddonRunsExtension.extraModsOf]
     * @param versions the versions of the runs
     * @return each such extra mod with the Gradle property that sets the version of its module, such as
     *     `addon.cobblemon`, in the order of [extraMods]
     */
    fun ownModules(cell: Cell, extraMods: List<Any>, versions: AddonVersions): List<Pair<Any, String>> {
        val own = Side.entries.flatMap { of(cell, it, versions).mods }.mapNotNull(::moduleOf).toSet()
        val properties = VERSION_PROPERTIES + ("${versions.group}:$UNIVERSAL_ARTIFACT" to "addon.atlantis")
        return extraMods.mapNotNull { notation ->
            moduleOfNotation(notation)?.takeIf { it in own }?.let { module -> properties[module]?.let { notation to it } }
        }
    }

    /**
     * Whether the server of a cell needs Fabric Loader's dependency override for Cobblemon. Arclight Fabric runs Fabric
     * Loader 0.16.14, and Cobblemon asks for 0.17.2, but runs on it.
     *
     * @param cell the cell
     * @return whether the override is needed
     */
    fun needsFabricLoaderOverride(cell: Cell): Boolean = cell.platform == Platform.ARCLIGHT_FABRIC && cell.integration == Integration.COBBLEMON

    /**
     * Gives the module of an artifact.
     *
     * @param artifact the artifact
     * @return the module, as `group:name`, or `null` if the artifact is not a module or its module is not known before
     *     resolution
     */
    fun moduleOf(artifact: RunArtifact): String? = when (artifact) {
        is RunArtifact.Module -> moduleOfNotation(artifact.notation)
        is RunArtifact.Extra -> moduleOfNotation(artifact.notation)
        is RunArtifact.Download, is RunArtifact.Local -> null
    }

    /**
     * Gives the module of a dependency notation.
     *
     * @param notation a `group:name:version` string or a module dependency
     * @return the module, as `group:name`, or `null` for other notations
     */
    fun moduleOfNotation(notation: Any): String? = when (notation) {
        is CharSequence -> notation.split(':').takeIf { it.size >= 2 }?.let { "${it[0]}:${it[1]}" }
        is ModuleDependency -> notation.group?.let { "$it:${notation.name}" }
        else -> null
    }

    /**
     * Tells if the dependencies of a Gradle configuration are on the run class path of a side of the Fabric dev runs.
     * The server has the runtime class path of `main` and Loom's remap configurations of `main` and `addonRun`. The
     * client has these too, and those of `client` and `addonRunClient`.
     *
     * @param configuration the name of the configuration
     * @param side the side
     * @return `true` if the configuration is on that class path
     */
    fun isOnClassPath(configuration: String, side: Side): Boolean =
        SERVER_CLASS_PATH.matches(configuration) || side == Side.CLIENT && CLIENT_CLASS_PATH.matches(configuration)

    /**
     * Gives the mods of an integration.
     *
     * @param loader the loader of the runtime
     * @param integration the integration
     * @param versions the versions of the runs
     * @param localJars the local files that replace downloads, by their Gradle property
     * @return the mods
     */
    private fun integrationMods(loader: Platform, integration: Integration, versions: AddonVersions, localJars: Map<String, File>): List<RunArtifact> = when (integration) {
        Integration.PIXELMON -> listOf(localOrDownload(RunFiles.pixelmon(versions.pixelmon, versions.minecraft), PIXELMON_JAR_PROPERTY, versions.checksums.pixelmon, localJars))
        Integration.COBBLEMON -> if (loader == Platform.NEOFORGE) {
            listOf(RunArtifact.Module("com.cobblemon:neoforge:${versions.cobblemon}"), RunArtifact.Module("maven.modrinth:kotlin-for-forge:${versions.kotlinForForge}"))
        } else {
            listOf(RunArtifact.Module("com.cobblemon:fabric:${versions.cobblemon}"))
        }
        Integration.NONE, Integration.VAULT -> emptyList()
    }

    /**
     * Gives the local file of a Gradle property, or the download that it replaces.
     *
     * @param file the file to download
     * @param property the Gradle property
     * @param sha256 the expected SHA-256 of the download, or `null` if it is not known
     * @param localJars the local files, by their Gradle property
     * @return the artifact
     */
    private fun localOrDownload(file: RunFile, property: String, sha256: String?, localJars: Map<String, File>): RunArtifact =
        localJars[property]?.let { RunArtifact.Local(it, property) } ?: RunArtifact.Download(file.url, file.fileName, property, sha256)

    /**
     * Drops the artifacts whose module came earlier in the list or is skipped.
     *
     * @param artifacts the artifacts, in order
     * @param skipped the modules to drop, as `group:name`
     * @return the artifacts that stay, in order
     */
    private fun distinct(artifacts: List<RunArtifact>, skipped: Set<String>): List<RunArtifact> {
        val seen = skipped.toMutableSet()
        return artifacts.filter { artifact -> moduleOf(artifact)?.let(seen::add) ?: true }
    }

    private const val UNIVERSAL_ARTIFACT = "atlantis"

    private val SERVER_CLASS_PATH = Regex("runtimeClasspath|addonRunRuntimeClasspath|mod(AddonRun)?(Implementation|Api|RuntimeOnly|LocalRuntime)")

    private val CLIENT_CLASS_PATH = Regex("clientRuntimeClasspath|addonRunClientRuntimeClasspath|mod(Client|AddonRunClient)(Implementation|Api|RuntimeOnly|LocalRuntime)")

    private val VERSION_PROPERTIES = mapOf(
        "net.fabricmc.fabric-api:fabric-api" to "addon.fabricApi",
        "com.cobblemon:neoforge" to "addon.cobblemon",
        "com.cobblemon:fabric" to "addon.cobblemon",
        "maven.modrinth:kotlin-for-forge" to "addon.kotlinForForge"
    )
}
