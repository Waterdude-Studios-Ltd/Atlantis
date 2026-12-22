package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonExtension
import de.waterdu.atlantis.addon.gradle.AddonHotswapExtension
import de.waterdu.atlantis.addon.gradle.AddonVersions
import net.neoforged.moddevgradle.dsl.NeoForgeExtension
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.FileCollection
import org.gradle.api.plugins.BasePlugin
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.language.base.plugins.LifecycleBasePlugin
import java.io.File

/**
 * Sets up the hidden NeoForge run project `:addon-runs-neoforge` with ModDevGradle, the NeoForge version and the
 * Parchment mappings of the addon. [AddonSettingsPlugin] applies it only when a selected cell runs NeoForge. It reads the
 * selected cells and the versions from the settings plugin, at configuration time only.
 *
 * - **NeoForge cells** get a server run `runAddonServer<cell>` ("Addon Server (NeoForge, Pixelmon)") and a client run
 *   `runAddonClient<cell>` ("Addon Client (NeoForge, Pixelmon)"), with the names of [RunNames] and the game folders of
 *   [RunFolders] in the addon project.
 * - **Arclight NeoForge cells** get a client run only, which joins the port of the Arclight server. The addon project
 *   has the Arclight server run. A NeoForge client of this project's version joins Arclight's older NeoForge server.
 *
 * Atlantis loads as the universal jar, which the cell's prepare task puts into the `mods` folder of the run, because only
 * that jar has the FML locators of early addon mixins. Pixelmon, or Cobblemon and Kotlin for Forge, go into `mods` too.
 * The addon is never on the class path of this project: the runs load it as the dev addon from the output folders of
 * the addon project. The servers load `main`, which this project resolves through the `classes` and `resources`
 * variants of that project. The clients also load `client` and the folder of the list of client classes, which this
 * project resolves through the configuration `addonClientElements` of that project, and turn Trident's file watcher
 * off.
 *
 * The runs use the source set `runs`, the only source set with NeoForge and Minecraft, so that only the runs set up
 * NeoForge. Its `runsClasses` task depends on the variants of the addon project, so that a build of the IDE run's module,
 * `<root>.addon-runs-neoforge.runs`, compiles the addon and writes the list of client classes. The `main` and `test`
 * source sets stay empty, without Minecraft, so `jar`, `test` and `check` of the build do not set up NeoForge.
 *
 * Each run runs the cell's prepare task first, and each server run also the task that records its cell as the active
 * run ([RecordActiveRun]), in Gradle and in the IDE. With hotswap on, the server runs get Atlantis' agent from
 * [AgentJar], which extracts it from the universal jar before each server run, and Trident's hotswap properties. Only a
 * selected NeoForge cell with hotswap on sets up the agent, and an IDE sync never extracts it, so that a sync does not
 * need the universal jar. With [AddonHotswapExtension.jbr], the Gradle tasks of the server runs use a JetBrains
 * Runtime.
 *
 * The project builds nothing of its own: `jar`, `assemble`, `build` and `clean` do nothing, so that `build` and
 * `clean` of the addon do not set up NeoForge or delete the files of the runs.
 *
 * The runs need the addon project evaluated first. A build script of the addon project that evaluates this project
 * during its own evaluation, with `evaluationDependsOnChildren()` or `evaluationDependsOn(":addon-runs-neoforge")`, fails
 * with a message, because the IDE runs would be missing.
 */
class NeoForgeRunsPlugin : Plugin<Project> {

    /**
     * Applies the plugin to the hidden NeoForge run project.
     *
     * @param project the hidden project
     * @throws GradleException if the build does not apply the settings plugin, if the root project does not apply the
     *     addon plugin, or if the root project evaluates this project during its own evaluation
     */
    override fun apply(project: Project) = with(project) {
        val runs = AddonRunsExtension.find(gradle)
            ?: throw GradleException("The hidden NeoForge run project needs the settings plugin de.waterdu.atlantis.addon.settings.")
        val versions = runs.versions
        pluginManager.apply(MODDEV_PLUGIN)
        addRepositories(versions)
        extensions.configure(JavaPluginExtension::class.java) {
            toolchain.languageVersion.set(JavaLanguageVersion.of(versions.java))
        }
        turnOffBuild()

        val runSourceSet = extensions.getByType(SourceSetContainer::class.java).create(RUNS_SOURCE_SET)
        val addonProject = rootProject
        val devAddon = devAddon(addonProject, runSourceSet)
        val neoForge = extensions.getByType(NeoForgeExtension::class.java)
        neoForge.enable {
            version = versions.neoforge
            enabledSourceSets = setOf(runSourceSet)
        }
        neoForge.parchment {
            minecraftVersion.set(versions.minecraft)
            mappingsVersion.set(versions.parchment)
        }

        var added = false
        val add = {
            added = project.addRuns(neoForge, addonProject, runs.cells, versions, runs.network, devAddon, runSourceSet)
        }
        if (addonProject.state.executed) {
            add()
        } else {
            addonProject.afterEvaluate { add() }
        }

        afterEvaluate {
            if (!added && addonProject.state.failure == null) {
                throw GradleException("The hidden NeoForge run project was evaluated before the addon project, so it has no runs. Remove evaluationDependsOnChildren() or evaluationDependsOn(\"$path\") from the build script of the addon project.")
            }
        }
    }

    /**
     * Adds the runs of the selected cells. It needs the tasks and the hotswap settings of the addon project, so it runs
     * when the addon project is evaluated. Gradle evaluates the addon project first, but an `allprojects { }` block, in
     * an init script or in the addon's build script, can apply this plugin before that.
     *
     * @param neoForge the ModDevGradle extension
     * @param addonProject the addon project
     * @param cells the selected cells
     * @param versions the versions of the runs
     * @param network the ports and the server address of the runs
     * @param devAddon the output folders of the addon project that the runs load
     * @param runSourceSet the source set of the runs
     * @return `true` if the runs were added, `false` if the evaluation of the addon project failed
     * @throws GradleException if the addon project does not apply the addon plugin
     */
    private fun Project.addRuns(
        neoForge: NeoForgeExtension,
        addonProject: Project,
        cells: Set<Cell>,
        versions: AddonVersions,
        network: RunNetwork,
        devAddon: DevAddon,
        runSourceSet: SourceSet
    ): Boolean {
        if (addonProject.state.failure != null) {
            return false
        }

        val hotswap = addonProject.extensions.findByType(AddonExtension::class.java)?.hotswap
            ?: throw GradleException("The hidden NeoForge run project runs the addon of the root project, so the root project must apply the addon plugin de.waterdu.atlantis.addon.")
        val agent = if (hotswap.enabled.get() && cells.any { it.platform == Platform.NEOFORGE }) agent(versions) else null

        val servers = mutableSetOf<String>()
        val clients = mutableSetOf<String>()
        for (cell in cells) {
            if (cell.platform == Platform.NEOFORGE) {
                server(neoForge, addonProject, cell, devAddon.server, hotswap, agent, runSourceSet)
                servers += RunNames.serverTask(cell)
            }

            if (cell.platform.loader == Platform.NEOFORGE) {
                client(neoForge, addonProject, cell, network, devAddon.client, runSourceSet)
                clients += RunNames.clientTask(cell)
            }
        }

        tasks.matching { it.name in servers || it.name in clients }.configureEach { group = GROUP }

        if (agent != null && hotswap.jbr.get()) {
            val launcher = HotswapArguments.jbrLauncher(this, versions)
            tasks.withType(JavaExec::class.java).matching { it.name in servers }.configureEach { javaLauncher.set(launcher) }
        }

        return true
    }

    /**
     * Adds the repositories of the universal Atlantis jar and of Parchment. ModDevGradle adds those of NeoForge and
     * Minecraft.
     *
     * @param versions the versions of the runs
     */
    private fun Project.addRepositories(versions: AddonVersions) {
        repositories.mavenLocal()
        repositories.maven {
            name = "Waterdude"
            setUrl("https://waterdu.de/maven")
            content { includeGroupAndSubgroups(versions.group) }
        }
        repositories.exclusiveContent {
            forRepository {
                repositories.maven {
                    name = "ParchmentMC"
                    setUrl("https://maven.parchmentmc.org")
                }
            }
            filter { includeGroup("org.parchmentmc.data") }
        }
    }

    /**
     * Makes `jar`, `assemble`, `build` and `clean` do nothing. A disabled task still runs its dependencies, so
     * `assemble` and `build` also lose theirs. It runs after evaluation, after ModDevGradle has added its own.
     */
    private fun Project.turnOffBuild() {
        afterEvaluate {
            tasks.named(JavaPlugin.JAR_TASK_NAME) { enabled = false }
            tasks.named(BasePlugin.CLEAN_TASK_NAME) { enabled = false }
            listOf(BasePlugin.ASSEMBLE_TASK_NAME, LifecycleBasePlugin.BUILD_TASK_NAME).forEach { name ->
                tasks.named(name) {
                    setDependsOn(emptyList<Any>())
                    enabled = false
                }
            }
        }
    }

    /**
     * Resolves the output folders of the addon project, without its jar, and makes the `classes` task of the runs'
     * source set depend on them: those of `main` through the `classes` and `resources` variants, and those of `client`
     * and the folder of the list of client classes through the configuration `addonClientElements`.
     *
     * @param addonProject the addon project
     * @param runSourceSet the source set of the runs
     * @return the folders of the server runs and of the client runs, for [HotswapArguments.DEV_PROPERTY]
     */
    private fun Project.devAddon(addonProject: Project, runSourceSet: SourceSet): DevAddon {
        val addonDev = configurations.create(ADDON_DEV) {
            isTransitive = false
            isCanBeConsumed = false
            description = "The addon project, which the runs load as the dev addon from its output folders. It is never on the class path."
        }
        dependencies.add(ADDON_DEV, dependencies.project(mapOf("path" to addonProject.path)))

        /**
         * Gives the files of a variant of the addon project.
         *
         * @param element the library elements of the variant
         * @return the files
         */
        fun variant(element: String): FileCollection = addonDev.incoming.artifactView {
            attributes { attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements::class.java, element)) }
        }.files

        val addonDevClient = configurations.create(ADDON_DEV_CLIENT) {
            isTransitive = false
            isCanBeConsumed = false
            description = "The client part of the addon project, which the client runs load with the main part from its output folders. It is never on the class path."
            attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, AddonClientElements.USAGE)) }
        }
        dependencies.add(ADDON_DEV_CLIENT, dependencies.project(mapOf("path" to addonProject.path)))

        val classes = variant(LibraryElements.CLASSES)
        val resources = variant(LibraryElements.RESOURCES)
        val client = addonDevClient.incoming.files
        tasks.named(runSourceSet.classesTaskName) { dependsOn(classes, resources, client) }

        val server = provider { (classes.files + resources.files).joinToString(File.pathSeparator) { it.absolutePath } }
        val withClient = provider { (classes.files + resources.files + client.files).joinToString(File.pathSeparator) { it.absolutePath } }
        return DevAddon(server, withClient)
    }

    /**
     * Registers the task that extracts Atlantis' agent from the universal Atlantis jar of the addon's Atlantis version.
     *
     * @param versions the versions of the runs
     * @return the task and its agent jar
     */
    private fun Project.agent(versions: AddonVersions): Agent {
        val universal = configurations.create(ATLANTIS_UNIVERSAL) {
            isTransitive = false
            isCanBeConsumed = false
            description = "The universal Atlantis jar, from which the server runs take Atlantis' agent."
        }
        dependencies.add(ATLANTIS_UNIVERSAL, IntegrationArtifacts.universalJar(versions))
        val file = layout.buildDirectory.file("atlantis-agent/${AgentJar.FILE_NAME}")
        return Agent(AgentJar.register(this, universal, versions.java, file), file.get().asFile)
    }

    /**
     * Adds the server run of a NeoForge cell.
     *
     * @param neoForge the ModDevGradle extension
     * @param addonProject the addon project
     * @param cell the cell
     * @param devAddon the output folders of the addon project
     * @param hotswap the hotswap settings
     * @param agent the agent, or `null` if hotswap is off
     * @param runSourceSet the source set of the runs
     */
    private fun server(
        neoForge: NeoForgeExtension,
        addonProject: Project,
        cell: Cell,
        devAddon: Provider<String>,
        hotswap: AddonHotswapExtension,
        agent: Agent?,
        runSourceSet: SourceSet
    ) {
        neoForge.runs.register(RunNames.serverRun(cell)) {
            server()
            sourceSet.set(runSourceSet)
            ideName.set(RunNames.serverIdeName(addonProject, cell))
            gameDirectory.set(addonProject.layout.projectDirectory.dir(RunFolders.server(cell)))
            systemProperties.put(HotswapArguments.DEV_PROPERTY, devAddon)
            programArgument(NOGUI)
            taskBefore(addonProject.tasks.named(RunNames.prepareTask(cell)))
            taskBefore(addonProject.tasks.named(RunNames.activeRunTask(cell)))
            if (agent != null) {
                taskBefore(agent.task)
                jvmArgument("-javaagent:${agent.file.absolutePath}")
                jvmArguments.addAll(HotswapArguments.of(hotswap))
            }
        }
    }

    /**
     * Adds the client run that joins the server of a cell, with a quick play of the cell's port. It loads the main and
     * the client part of the addon, and turns Trident's file watcher off.
     *
     * @param neoForge the ModDevGradle extension
     * @param addonProject the addon project
     * @param cell the cell whose server the client joins
     * @param network the ports and the server address of the runs
     * @param devAddon the output folders of the main and the client part, and the folder of the list of client classes
     * @param runSourceSet the source set of the runs
     */
    private fun client(neoForge: NeoForgeExtension, addonProject: Project, cell: Cell, network: RunNetwork, devAddon: Provider<String>, runSourceSet: SourceSet) {
        neoForge.runs.register(RunNames.clientRun(cell)) {
            client()
            sourceSet.set(runSourceSet)
            ideName.set(RunNames.clientIdeName(addonProject, cell))
            gameDirectory.set(addonProject.layout.projectDirectory.dir(RunFolders.client(cell)))
            systemProperties.put(HotswapArguments.DEV_PROPERTY, devAddon)
            systemProperties.put(HotswapArguments.WATCH_PROPERTY, "false")
            programArgument(QUICK_PLAY)
            programArgument("${network.clientHost}:${network.serverPort(cell)}")
            taskBefore(addonProject.tasks.named(RunNames.prepareTask(cell)))
        }
    }

    /**
     * The output folders of the addon project that the runs load as the dev addon, as paths joined by the path
     * separator.
     *
     * @property server the folders of `main`, for the server runs
     * @property client the folders of `main` and `client` and the folder of the list of client classes, for the client
     *     runs
     */
    private data class DevAddon(val server: Provider<String>, val client: Provider<String>)

    /**
     * The task that extracts Atlantis' agent, and its agent jar.
     *
     * @property task the task
     * @property file the agent jar
     */
    private data class Agent(val task: TaskProvider<AgentJar>, val file: File)

    private companion object {
        const val MODDEV_PLUGIN = "net.neoforged.moddev"
        const val GROUP = "addon"
        const val ADDON_DEV = "addonDev"
        const val ADDON_DEV_CLIENT = "addonDevClient"
        const val ATLANTIS_UNIVERSAL = "atlantisUniversal"
        const val RUNS_SOURCE_SET = "runs"
        const val NOGUI = "nogui"
        const val QUICK_PLAY = "--quickPlayMultiplayer"
    }
}
