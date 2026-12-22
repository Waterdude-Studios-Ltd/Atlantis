package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonHotswapExtension
import de.waterdu.atlantis.addon.gradle.AddonVersions
import de.waterdu.atlantis.addon.gradle.GenerateClientClasses
import net.fabricmc.loom.api.LoomGradleExtensionAPI
import net.fabricmc.loom.task.prod.AbstractProductionRunTask
import net.fabricmc.loom.task.prod.ClientProductionRunTask
import net.fabricmc.loom.task.prod.ServerProductionRunTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.Jar
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import java.io.File
import java.util.jar.JarFile

/**
 * Adds the runs of the Fabric cells to the addon project.
 *
 * - **Fabric × None** gets two Loom dev runs on Mojang names: the server `runAddonServerFabricNone` ("Addon Server
 *   (Fabric, None)") loads the output folders of `main` as the dev addon, and the client `runAddonClientFabricNone`
 *   ("Addon Client (Fabric, None)") loads those of `main` and `client` and the folder of the list of client classes,
 *   and joins the server. The server uses the `addonRun` source set, whose run class path has Atlantis and Fabric API
 *   and extends the runtime class path of `main`, so the mods that the author adds there reach the runs. The client
 *   uses the `addonRunClient` source set, whose run class path extends the runtime class path of `client`, so that it
 *   has the client classes of Minecraft and the client half of each mod that Loom splits. The `classes` task of each
 *   source set and the run tasks depend on the cell's prepare task, because an IDE run builds the source set before it
 *   starts.
 * - **Fabric × Cobblemon** gets two Loom production runs on intermediary names, which are Gradle tasks only:
 *   `runAddonServerFabricCobblemon` and `runAddonClientFabricCobblemon`. The prepare task puts Atlantis, Fabric API and
 *   Cobblemon into their `mods` folders as they are shipped, and Fabric Loader loads them from there, so the runs add no
 *   mods of their own and the addon's build needs no Kotlin plugin. Both runs load the addon as its jar, which Atlantis
 *   remaps to intermediary, so both tasks build the jar first. The server leaves out the client classes of the jar.
 * - **Arclight Fabric × Cobblemon** gets the same production client, `runAddonClientArclightFabricCobblemon`, which
 *   uses the client folder of Fabric × Cobblemon and joins the port of the Arclight cell.
 * - **Arclight Fabric × None and × Vault** get a Loom dev client each, `runAddonClientArclightFabricNone` and
 *   `runAddonClientArclightFabricVault`, which use the client folder of Fabric × None and join the port of their
 *   Arclight cell. They prepare their own cell first: the task depends on the cell's prepare task, and the IntelliJ run
 *   configuration runs it before launch. The `classes` task of `addonRunClient` does not depend on it, so that a build
 *   of the dev runs does not prepare an Arclight server. [ArclightRuns] adds the Arclight servers.
 *
 * Each client run turns Trident's file watcher off, because a client does not reload its addons.
 *
 * Loom marks its production run tasks as untracked only on their abstract base class, which Gradle does not apply to
 * them, so they would be up to date at their second start. This plugin marks each of them as untracked.
 *
 * Loom's default `client` and `server` runs get no IntelliJ run configurations, so that IntelliJ gets only the runs of
 * the cells, and their tasks `runClient` and `runServer` fail with the names of the runs to use.
 *
 * Each server run first runs [RecordActiveRun], which records its cell as the active run for `addonReload` and
 * `addonStop`. The IntelliJ run configuration of the dev server runs the cell's prepare task and then [RecordActiveRun]
 * as one Gradle step before launch, so that an IntelliJ start prepares the game folders too. The runs that are Gradle
 * tasks get IntelliJ Gradle run configurations from [GenerateAddonIdeaRuns].
 *
 * With hotswap on, each server run loads Atlantis' agent and turns on Trident's hotswap, reload and file watcher. The dev
 * run takes the agent from the remapped `atlantis-fabric` jar on its class path, so that Fabric Loader does not see a
 * second copy of Atlantis. The production server takes it from the universal jar in its `mods` folder.
 */
object FabricRuns {

    /**
     * Adds the runs of the selected Fabric cells.
     *
     * @param project the addon project
     * @param cells the selected cells
     * @param versions the versions of the runs
     * @param network the ports and the server address of the runs
     * @param hotswap the hotswap settings of the server runs
     * @param sourceSets the source sets of the dev runs
     * @param ideaRuns the task that writes the IntelliJ run configurations of Gradle task runs
     */
    fun configure(
        project: Project,
        cells: Set<Cell>,
        versions: AddonVersions,
        network: RunNetwork,
        hotswap: AddonHotswapExtension,
        sourceSets: RunSourceSets,
        ideaRuns: TaskProvider<GenerateAddonIdeaRuns>
    ) = with(project) {
        val loom = extensions.getByType<LoomGradleExtensionAPI>()
        turnOffDefaultRuns(loom, cells.first())

        val devServers = mutableListOf<Cell>()
        val devClients = mutableListOf<Cell>()
        val productionServers = mutableListOf<Pair<Cell, TaskProvider<ServerProductionRunTask>>>()
        for (cell in cells) {
            val serverRuntime = IntegrationArtifacts.runtime(cell, Side.SERVER)
            val clientRuntime = IntegrationArtifacts.runtime(cell, Side.CLIENT)
            if (cell.platform == Platform.FABRIC && serverRuntime == RunRuntime.FABRIC_DEV) {
                devServer(loom, cell, sourceSets.server, ideaRuns)
                devServers += cell
            }

            if (cell.platform == Platform.FABRIC && serverRuntime == RunRuntime.FABRIC_PRODUCTION) {
                productionServers += cell to productionServer(cell, versions, ideaRuns)
            }

            if (cell.platform.loader == Platform.FABRIC && clientRuntime == RunRuntime.FABRIC_DEV) {
                devClient(loom, cell, network, sourceSets.client, ideaRuns)
                devClients += cell
            }

            if (cell.platform.loader == Platform.FABRIC && clientRuntime == RunRuntime.FABRIC_PRODUCTION) {
                productionClient(cell, network, ideaRuns)
            }
        }

        afterEvaluate {
            configureDevServers(loom, devServers, versions, hotswap, sourceSets.server)
            configureDevClients(loom, devClients)
            configureProductionServers(productionServers, versions, hotswap)
        }
    }

    /**
     * Keeps Loom's default `client` and `server` runs, without IntelliJ run configurations, and makes their tasks
     * `runClient` and `runServer` fail with the names of the runs of the first selected cell. The runs stay because
     * Fabric API's data generation and test runs copy them by name.
     *
     * @param loom the Loom extension of the project
     * @param first the first selected cell
     */
    private fun Project.turnOffDefaultRuns(loom: LoomGradleExtensionAPI, first: Cell) {
        loom.runs.matching { it.name in LOOM_DEFAULT_RUNS }.configureEach { ideConfigGenerated(false) }

        mapOf(LOOM_CLIENT_TASK to RunNames.clientTask(first), LOOM_SERVER_TASK to RunNames.serverTask(first)).forEach { (name, replacement) ->
            val message = "The addon plugin turns $name off. Run $replacement, the run of the cell ${first.displayName}, or the run of another selected cell."
            tasks.named(name) {
                description = message
                doFirst { throw GradleException(message) }
            }
        }
    }

    /**
     * Adds the Loom dev server run of a cell.
     *
     * @param loom the Loom extension of the project
     * @param cell the cell
     * @param addonRun the source set of the dev servers
     * @param ideaRuns the task that writes the IntelliJ run configurations
     */
    private fun Project.devServer(loom: LoomGradleExtensionAPI, cell: Cell, addonRun: SourceSet, ideaRuns: TaskProvider<GenerateAddonIdeaRuns>) {
        val prepare = tasks.named(RunNames.prepareTask(cell))
        tasks.named(addonRun.classesTaskName) { dependsOn(prepare) }

        loom.runs.create(RunNames.serverRun(cell)) {
            server()
            configName = RunNames.serverIdeName(project, cell)
            appendProjectPathToConfigName.set(false)
            source(addonRun)
            runDir(RunFolders.server(cell))
            ideConfigGenerated(true)
        }

        val task = tasks.named(RunNames.serverTask(cell)) {
            group = GROUP
            dependsOn(prepare)
        }
        RecordActiveRun.recordBefore(this, cell, task)
        val before = "${GenerateAddonIdeaRuns.taskPath(this, prepare.name)} ${RecordActiveRun.taskPath(this, cell)}"
        val fileName = GenerateAddonIdeaRuns.loomFileName(this, RunNames.serverIdeName(this, cell))
        ideaRuns.configure {
            gameFolders.add(layout.projectDirectory.dir(RunFolders.server(cell)).asFile)
            beforeRuns.put(fileName, before)
            loomRuns.add(fileName)
        }
    }

    /**
     * Adds the Loom dev client run that joins the server of a cell. For a Fabric cell, the `classes` task of
     * `addonRunClient` runs the cell's prepare task, as for the dev server. For an Arclight Fabric cell, the IntelliJ
     * run configuration runs it before launch. A sync deletes an unchanged IntelliJ run configuration of the client
     * that runs another module, such as `addonRun` of an older plugin, so that Loom writes it again.
     *
     * @param loom the Loom extension of the project
     * @param cell the cell whose server the client joins
     * @param network the ports and the server address of the runs
     * @param addonRunClient the source set of the dev clients
     * @param ideaRuns the task that writes the IntelliJ run configurations
     */
    private fun Project.devClient(loom: LoomGradleExtensionAPI, cell: Cell, network: RunNetwork, addonRunClient: SourceSet, ideaRuns: TaskProvider<GenerateAddonIdeaRuns>) {
        val prepare = tasks.named(RunNames.prepareTask(cell))
        if (cell.platform == Platform.FABRIC) {
            tasks.named(addonRunClient.classesTaskName) { dependsOn(prepare) }
        } else {
            val path = GenerateAddonIdeaRuns.taskPath(this, prepare.name)
            val clientFile = GenerateAddonIdeaRuns.loomFileName(this, RunNames.clientIdeName(this, cell))
            ideaRuns.configure { beforeRuns.put(clientFile, path) }
        }

        loom.runs.create(RunNames.clientRun(cell)) {
            client()
            configName = RunNames.clientIdeName(project, cell)
            appendProjectPathToConfigName.set(false)
            source(addonRunClient)
            runDir(RunFolders.client(cell))
            ideConfigGenerated(true)
            programArgs(QUICK_PLAY, "${network.clientHost}:${network.serverPort(cell)}")
        }

        tasks.named(RunNames.clientTask(cell)) {
            group = GROUP
            dependsOn(prepare)
        }
        val fileName = GenerateAddonIdeaRuns.loomFileName(this, RunNames.clientIdeName(this, cell))
        ideaRuns.configure {
            gameFolders.add(layout.projectDirectory.dir(RunFolders.client(cell)).asFile)
            loomRuns.add(fileName)
            quickPlay.put(fileName, "${network.clientHost}:${network.serverPort(cell)}")
            modules.put(fileName, GenerateAddonIdeaRuns.moduleName(this@devClient, addonRunClient))
        }
    }

    /**
     * Adds the Loom production server run of a cell. It adds no mods of its own, because the prepare task fills the
     * `mods` folder, and loads the addon as its jar.
     *
     * @param cell the cell
     * @param versions the versions of the runs
     * @param ideaRuns the task that writes the IntelliJ run configurations
     * @return the task of the run
     */
    private fun Project.productionServer(cell: Cell, versions: AddonVersions, ideaRuns: TaskProvider<GenerateAddonIdeaRuns>): TaskProvider<ServerProductionRunTask> {
        val jar = tasks.named<Jar>(JavaPlugin.JAR_TASK_NAME)
        val task = tasks.register<ServerProductionRunTask>(RunNames.serverTask(cell)) {
            group = GROUP
            description = "Starts the Fabric production server of the cell ${cell.displayName}. It loads the addon as its jar."
            doNotTrackState(UNTRACKED)
            dependsOn(RunNames.prepareTask(cell), jar)
            mods.setFrom()
            runDir.set(layout.projectDirectory.dir(RunFolders.server(cell)))
            loaderVersion.set(versions.fabricLoader)
            minecraftVersion.set(versions.minecraft)
            installPropertiesJar.set(layout.buildDirectory.file("addon/runs/${cell.id}/server_properties.jar"))
            jvmArgs.add(provider { "-D${HotswapArguments.DEV_PROPERTY}=${jar.get().archiveFile.get().asFile.absolutePath}" })
        }
        RecordActiveRun.recordBefore(this, cell, task)
        addGradleRun(ideaRuns, RunNames.serverIdeName(project, cell), task, RunFolders.server(cell))
        return task
    }

    /**
     * Adds the Loom production client run that joins the server of a cell. It adds no mods of its own, because the
     * prepare task fills the `mods` folder, and loads the addon as its jar, with Trident's file watcher off.
     *
     * @param cell the cell whose server the client joins
     * @param network the ports and the server address of the runs
     * @param ideaRuns the task that writes the IntelliJ run configurations
     */
    private fun Project.productionClient(cell: Cell, network: RunNetwork, ideaRuns: TaskProvider<GenerateAddonIdeaRuns>) {
        val jar = tasks.named<Jar>(JavaPlugin.JAR_TASK_NAME)
        val task = tasks.register<ClientProductionRunTask>(RunNames.clientTask(cell)) {
            group = GROUP
            description = "Starts a Fabric production client that joins the server of the cell ${cell.displayName}. It loads the addon as its jar."
            doNotTrackState(UNTRACKED)
            dependsOn(RunNames.prepareTask(cell), jar)
            mods.setFrom()
            runDir.set(layout.projectDirectory.dir(RunFolders.client(cell)))
            programArgs.addAll(QUICK_PLAY, "${network.clientHost}:${network.serverPort(cell)}")
            jvmArgs.add(provider { "-D${HotswapArguments.DEV_PROPERTY}=${jar.get().archiveFile.get().asFile.absolutePath}" })
            jvmArgs.add(HotswapArguments.NO_WATCH)
        }
        addGradleRun(ideaRuns, RunNames.clientIdeName(project, cell), task, RunFolders.client(cell))
    }

    /**
     * Adds a production run to the IntelliJ run configurations as a Gradle run, and its game folder to the folders that
     * the task makes.
     *
     * @param ideaRuns the task that writes the IntelliJ run configurations
     * @param name the name of the run in the IDE
     * @param task the task of the run
     * @param folder the game folder of the run, relative to the project
     */
    private fun Project.addGradleRun(ideaRuns: TaskProvider<GenerateAddonIdeaRuns>, name: String, task: TaskProvider<out AbstractProductionRunTask>, folder: String) {
        val path = GenerateAddonIdeaRuns.taskPath(this, task.name)
        ideaRuns.configure {
            gradleRuns.put(name, path)
            gameFolders.add(layout.projectDirectory.dir(folder).asFile)
        }
    }

    /**
     * Gives the dev server runs the addon's output folders and, with hotswap on, Atlantis' agent and Trident's hotswap
     * properties. It runs after evaluation, so that Loom has remapped the mods and the build script has configured the
     * extension, and so that folders that other plugins add later, such as Kotlin's, are included.
     *
     * @param loom the Loom extension of the project
     * @param cells the cells with a dev server run
     * @param versions the versions of the runs
     * @param hotswap the hotswap settings
     * @param addonRun the source set of the dev servers
     */
    private fun Project.configureDevServers(loom: LoomGradleExtensionAPI, cells: List<Cell>, versions: AddonVersions, hotswap: AddonHotswapExtension, addonRun: SourceSet) {
        if (cells.isEmpty()) {
            return
        }

        val main = extensions.getByType<SourceSetContainer>().getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val addonPaths = (main.output.classesDirs.files + listOfNotNull(main.output.resourcesDir)).joinToString(File.pathSeparator) { it.absolutePath }
        val enabled = hotswap.enabled.get()
        val agent = if (enabled) findAgentJar(addonRun) else null
        for (cell in cells) {
            loom.runs.named(RunNames.serverRun(cell)) {
                vmArg("-D${HotswapArguments.DEV_PROPERTY}=$addonPaths")
                if (agent != null) {
                    vmArg("-javaagent:${agent.absolutePath}")
                }

                if (enabled) {
                    vmArgs(HotswapArguments.of(hotswap))
                }
            }
        }

        if (enabled && hotswap.jbr.get()) {
            val names = cells.map(RunNames::serverTask).toSet()
            val launcher = HotswapArguments.jbrLauncher(this, versions)
            tasks.withType<JavaExec>().named { it in names }.configureEach { javaLauncher.set(launcher) }
        }
    }

    /**
     * Gives the dev client runs the output folders of `main` and `client` and the folder of the list of client classes
     * as the dev addon, with Trident's file watcher off. It runs after evaluation, so that folders that other plugins
     * add later, such as Kotlin's, are included.
     *
     * @param loom the Loom extension of the project
     * @param cells the cells with a dev client run
     */
    private fun Project.configureDevClients(loom: LoomGradleExtensionAPI, cells: List<Cell>) {
        if (cells.isEmpty()) {
            return
        }

        val sourceSets = extensions.getByType<SourceSetContainer>()
        val folders = listOf(SourceSet.MAIN_SOURCE_SET_NAME, CLIENT_SOURCE_SET).map(sourceSets::getByName)
            .flatMap { it.output.classesDirs.files + listOfNotNull(it.output.resourcesDir) }
        val list = tasks.named<GenerateClientClasses>(GENERATE_CLIENT_CLASSES).get().outputDirectory.get().asFile
        val addonPaths = (folders + list).joinToString(File.pathSeparator) { it.absolutePath }
        for (cell in cells) {
            loom.runs.named(RunNames.clientRun(cell)) {
                vmArg("-D${HotswapArguments.DEV_PROPERTY}=$addonPaths")
                vmArg(HotswapArguments.NO_WATCH)
            }
        }
    }

    /**
     * Gives the production server runs, with hotswap on, Atlantis' agent from the universal jar in their `mods` folder
     * and Trident's hotswap properties.
     *
     * @param servers the cells with a production server run, with the task of the run
     * @param versions the versions of the runs
     * @param hotswap the hotswap settings
     */
    private fun Project.configureProductionServers(servers: List<Pair<Cell, TaskProvider<ServerProductionRunTask>>>, versions: AddonVersions, hotswap: AddonHotswapExtension) {
        if (servers.isEmpty() || !hotswap.enabled.get()) {
            return
        }

        val properties = HotswapArguments.of(hotswap)
        val launcher = if (hotswap.jbr.get()) HotswapArguments.jbrLauncher(this, versions) else null
        for ((cell, task) in servers) {
            val agent = layout.projectDirectory.dir(RunFolders.server(cell)).file("mods/${IntegrationArtifacts.universalJarName(versions)}").asFile
            task.configure {
                jvmArgs.add("-javaagent:${agent.absolutePath}")
                jvmArgs.addAll(properties)
                if (launcher != null) {
                    javaLauncher.set(launcher)
                }
            }
        }
    }

    /**
     * Finds the Atlantis Fabric jar on the runtime class path of the dev runs, if it contains Atlantis' agent.
     *
     * @param addonRun the source set of the dev servers
     * @return the jar, or `null` if it is missing or has no agent
     */
    private fun Project.findAgentJar(addonRun: SourceSet): File? {
        val jar = runCatching { configurations.getByName(addonRun.runtimeClasspathConfigurationName).files }
            .onFailure { logger.warn("Can't resolve the class path of the addon runs to find Atlantis' agent: ${it.message}") }
            .getOrNull()
            ?.firstOrNull { it.isFile && it.name.startsWith(ATLANTIS_FABRIC) && it.name.endsWith(".jar") }
        if (jar == null) {
            logger.warn("Can't find $ATLANTIS_FABRIC on the class path of the addon runs, so the Fabric dev server doesn't load Atlantis' agent and can't hotswap.")
            return null
        }

        val premain = runCatching { JarFile(jar).use { it.manifest?.mainAttributes?.getValue(PREMAIN_CLASS) } }.getOrNull()
        if (premain == null) {
            logger.warn("${jar.name} has no $PREMAIN_CLASS, so the Fabric dev server can't load Atlantis' agent. Use a newer Atlantis to hotswap.")
            return null
        }

        return jar
    }

    private const val GROUP = "addon"
    private const val CLIENT_SOURCE_SET = "client"
    private const val GENERATE_CLIENT_CLASSES = "generateClientClasses"
    private const val UNTRACKED = "it starts the game, which changes its game folder"
    private const val QUICK_PLAY = "--quickPlayMultiplayer"
    private const val ATLANTIS_FABRIC = "atlantis-fabric"
    private const val PREMAIN_CLASS = "Premain-Class"
    private const val LOOM_CLIENT_TASK = "runClient"
    private const val LOOM_SERVER_TASK = "runServer"
    private val LOOM_DEFAULT_RUNS = setOf("client", "server")
}
