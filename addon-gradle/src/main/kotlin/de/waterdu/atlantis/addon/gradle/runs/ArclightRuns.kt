package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonHotswapExtension
import de.waterdu.atlantis.addon.gradle.AddonVersions
import de.waterdu.atlantis.addon.gradle.remote.ArclightLauncher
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
import org.gradle.process.CommandLineArgumentProvider
import java.io.File

/**
 * Adds the server runs of the Arclight cells to the addon project. Each Arclight cell gets a Gradle task,
 * `runAddonServer<cell>` ("Addon Server (Arclight NeoForge, Vault)" in IntelliJ), that starts the Arclight server jar
 * with [ArclightLauncher] in the cell's server folder.
 *
 * The cell's prepare task ([PrepareAddonRun]) downloads the Arclight jar into the plugin's cache and seeds its loader
 * installer, and installs the universal Atlantis jar (with Fabric API on Arclight Fabric) and the integration into
 * `mods`, and Vault and EssentialsX into `plugins` for a Vault cell. The run starts the Arclight jar from the cache, or
 * the local jar of `addon.arclight.jar`.
 *
 * - **Arclight NeoForge** runs on Mojang names, so the server loads the addon as the dev addon from the output folders
 *   of `main` and builds the addon's classes and the list of client classes first, so that the checks of the list fail
 *   the run too. With hotswap on, Trident's file watcher sees a change of the folders.
 * - **Arclight Fabric** runs on intermediary names, and Atlantis remaps only jar addons, so the server loads the addon
 *   as its jar and builds the jar first. `addonReload` builds the jar too. Trident's file watcher does not see a new
 *   jar, so a change reaches the server only through `addonReload`.
 *
 * Each server run first runs the cell's prepare task and [RecordActiveRun], which records its cell as the active run
 * for `addonReload` and `addonStop`. IntelliJ gets a Gradle run configuration for each server from
 * [GenerateAddonIdeaRuns], which starts the task, so the IDE run records its cell too.
 *
 * With hotswap on, the server loads Atlantis' agent from the universal jar in its `mods` folder, as Atlantis documents
 * for production servers, and gets Trident's hotswap properties ([HotswapArguments]). With [AddonHotswapExtension.jbr],
 * the task uses a JetBrains Runtime.
 *
 * The client of an Arclight cell is the client of the cell's loader ([Cell.client]): the NeoForge clients are in the
 * hidden NeoForge run project ([NeoForgeRunsPlugin]), and the Fabric clients are in [FabricRuns].
 */
object ArclightRuns {

    /**
     * Adds the server runs of the selected Arclight cells.
     *
     * @param project the addon project
     * @param cells the selected cells
     * @param versions the versions of the runs
     * @param hotswap the hotswap settings of the server runs
     * @param ideaRuns the task that writes the IntelliJ run configurations of Gradle task runs
     */
    fun configure(
        project: Project,
        cells: Set<Cell>,
        versions: AddonVersions,
        hotswap: AddonHotswapExtension,
        ideaRuns: TaskProvider<GenerateAddonIdeaRuns>
    ) {
        val servers = cells.filter { it.platform.isArclight }.map { cell -> cell to project.server(cell, versions, ideaRuns) }
        if (servers.isEmpty()) {
            return
        }

        project.afterEvaluate { configureServers(servers, versions, hotswap) }
    }

    /**
     * Adds the server run of an Arclight cell.
     *
     * @param cell the cell
     * @param versions the versions of the runs
     * @param ideaRuns the task that writes the IntelliJ run configurations
     * @return the task of the run
     * @throws GradleException if the cell is not an Arclight cell
     */
    private fun Project.server(cell: Cell, versions: AddonVersions, ideaRuns: TaskProvider<GenerateAddonIdeaRuns>): TaskProvider<JavaExec> {
        val download = IntegrationArtifacts.arclight(cell, versions) ?: throw GradleException("The cell ${cell.displayName} is not an Arclight cell.")
        val arclightJar = PrepareAddonRun.arclightJar(this, download)
        val folder = layout.projectDirectory.dir(RunFolders.server(cell))
        val main = extensions.getByType<SourceSetContainer>().getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val addon = if (cell.loadsAddonJar) listOf(JavaPlugin.JAR_TASK_NAME) else listOf(main.classesTaskName, GENERATE_CLIENT_CLASSES)
        val task = tasks.register<JavaExec>(RunNames.serverTask(cell)) {
            group = GROUP
            description = if (cell.loadsAddonJar) {
                "Starts the Arclight server of the cell ${cell.displayName}. It loads the addon as its jar."
            } else {
                "Starts the Arclight server of the cell ${cell.displayName}. It loads the addon from its output folders."
            }
            dependsOn(RunNames.prepareTask(cell), addon)
            ArclightLauncher.configure(this, arclightJar, folder)
        }
        RecordActiveRun.recordBefore(this, cell, task)
        val path = GenerateAddonIdeaRuns.taskPath(this, task.name)
        ideaRuns.configure {
            gradleRuns.put(RunNames.serverIdeName(project, cell), path)
            gameFolders.add(folder.asFile)
        }
        return task
    }

    /**
     * Gives the server runs the addon and, with hotswap on, Atlantis' agent and Trident's hotswap properties. It runs
     * after evaluation, so that the build script has configured the extension, and so that folders that other plugins
     * add later, such as Kotlin's, are included.
     *
     * @param servers the Arclight cells, with the task of their server run
     * @param versions the versions of the runs
     * @param hotswap the hotswap settings
     */
    private fun Project.configureServers(servers: List<Pair<Cell, TaskProvider<JavaExec>>>, versions: AddonVersions, hotswap: AddonHotswapExtension) {
        val main = extensions.getByType<SourceSetContainer>().getByName(SourceSet.MAIN_SOURCE_SET_NAME)
        val folders = (main.output.classesDirs.files + listOfNotNull(main.output.resourcesDir)).joinToString(File.pathSeparator) { it.absolutePath }
        val jar = tasks.named<Jar>(JavaPlugin.JAR_TASK_NAME).flatMap { it.archiveFile }
        val enabled = hotswap.enabled.get()
        val properties = if (enabled) HotswapArguments.of(hotswap) else emptyList()
        val launcher = if (enabled && hotswap.jbr.get()) HotswapArguments.jbrLauncher(this, versions) else null
        for ((cell, task) in servers) {
            val agent = layout.projectDirectory.dir(RunFolders.server(cell)).file("mods/${IntegrationArtifacts.universalJarName(versions)}").asFile
            task.configure {
                if (cell.loadsAddonJar) {
                    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-D${HotswapArguments.DEV_PROPERTY}=${jar.get().asFile.absolutePath}") })
                } else {
                    jvmArgs("-D${HotswapArguments.DEV_PROPERTY}=$folders")
                }

                if (enabled) {
                    jvmArgs("-javaagent:${agent.absolutePath}")
                    jvmArgs(properties)
                }

                if (launcher != null) {
                    javaLauncher.set(launcher)
                }
            }
        }
    }

    private const val GROUP = "addon"
    private const val GENERATE_CLIENT_CLASSES = "generateClientClasses"
}
