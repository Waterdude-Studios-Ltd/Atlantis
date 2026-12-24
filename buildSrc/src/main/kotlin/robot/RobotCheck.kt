package robot

import games.HEADLESS_VARIABLE
import games.LoaderRuns
import games.launchSpec
import games.requireHeadless
import games.runDependencies
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.process.ExecOperations
import java.io.File
import javax.inject.Inject

/**
 * Plays the scenarios of the robot checks: for each cell, a runner process starts a real server and a real client from the
 * launch settings of the loader's run tasks, and Cucumber plays the feature files with them. The task writes
 * `build/robot-checks/summary.txt`, and fails if a scenario failed or if a cell played none.
 *
 * The runner is a process of its own, because Cucumber and the libraries of its reports must not reach the class path of
 * the build.
 */
abstract class RobotCheck : DefaultTask() {

    /** The names of the cells, separated by commas; empty for all cells. */
    @get:Input
    abstract val cells: Property<String>

    /** A tag expression of Cucumber that chooses scenarios of the cells; empty for all of them. */
    @get:Input
    abstract val tags: Property<String>

    /** The name of the only scenario to play; empty for all of them. */
    @get:Input
    abstract val scenario: Property<String>

    /** How often each cell plays its scenarios, all with the same games. */
    @get:Input
    abstract val rounds: Property<Int>

    /** The folder of the feature files. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val features: DirectoryProperty

    /** The folder of the results, `build/robot-checks`. It is deleted when the task starts. */
    @get:Internal
    abstract val outputDirectory: DirectoryProperty

    /** The class path of the runner. */
    @get:Classpath
    abstract val runner: ConfigurableFileCollection

    /** The jar of the robot addon. */
    @get:Internal
    abstract val addon: ConfigurableFileCollection

    /** Starts the runner. */
    @get:Inject
    protected abstract val execOperations: ExecOperations

    /** Makes the file collections of the integrations. */
    @get:Inject
    protected abstract val objects: ObjectFactory

    /** The jars of the mods that the chosen cells need. */
    @get:Internal
    val downloads: Provider<List<ConfigurableFileCollection>>
        get() = cells.map { list -> chosen(list).mapNotNull { integrations[it.integration]?.mods }.distinct() }

    private val loaders = mutableMapOf<String, LoaderRuns>()
    private val integrations = mutableMapOf<Integration, IntegrationFiles>()

    init {
        listOf(cells, tags, scenario).forEach { it.convention("") }
        rounds.convention(1)
        dependsOn(addon)
        dependsOn(cells.map { chosenDependencies(chosen(it)) })
    }

    /**
     * Adds the run tasks of a loader.
     *
     * @param name the name of the loader, as [RobotCell.loader] has it
     * @param client the client run task
     * @param server the server run task
     */
    fun loader(name: String, client: TaskProvider<JavaExec>, server: TaskProvider<JavaExec>) {
        loaders[name] = LoaderRuns(client, server)
    }

    /**
     * Adds the files of an integration. They are resolved only for a cell that needs them.
     *
     * @param integration the integration
     * @param mods the jars of the mod
     * @param addons the jars of the addons that read its screens
     */
    fun integration(integration: Integration, mods: Any, addons: Any) {
        integrations[integration] = IntegrationFiles(objects.fileCollection().from(mods), objects.fileCollection().from(addons))
    }

    /**
     * Gives what the chosen cells need: the dependencies of the run tasks, and the files of the integrations.
     *
     * @param chosen the chosen cells
     * @return the dependencies
     */
    private fun chosenDependencies(chosen: List<RobotCell>): List<Any> =
        chosen.mapNotNull { loaders[it.loader] }.distinct().flatMap { it.client.runDependencies() + it.server.runDependencies() } +
            chosen.mapNotNull { integrations[it.integration] }.distinct().flatMap { listOf(it.mods, it.addons) }

    /**
     * Reads the cell list.
     *
     * @param list the names of the cells
     * @return the cells
     * @throws GradleException if a name is not a cell
     */
    private fun chosen(list: String): List<RobotCell> = try {
        RobotCell.parse(list)
    } catch (e: IllegalArgumentException) {
        throw GradleException(e.message.orEmpty(), e)
    }

    /**
     * Plays the chosen cells one after the other.
     */
    @TaskAction
    fun play() {
        requireHeadless("robotCheck", "-Pcells=neoforge-pixelmon", System.getenv(HEADLESS_VARIABLE))
        val folder = features.get().asFile
        val lost = scenariosWithoutCell(folder)
        if (lost.isNotEmpty()) {
            throw GradleException("No cell plays these scenarios. Give each one a tag of ${RobotCell.ALL.joinToString(", ") { it.tag }}:\n" + lost.joinToString("\n"))
        }

        val output = outputDirectory.get().asFile
        if (!output.deleteRecursively()) {
            throw GradleException("Cannot delete $output, which holds the results of an earlier run.")
        }

        output.mkdirs()

        val summary = File(output, "summary.txt")
        val results = chosen(cells.get()).map { cell ->
            val passed = play(cell, File(output, cell.name), folder)
            summary.appendText(File(output, "${cell.name}/summary.txt").readText())
            cell to passed
        }

        logger.lifecycle("Robot check summary:\n" + summary.readText().trimEnd())
        val failed = results.filter { !it.second }.map { it.first.name }
        if (failed.isNotEmpty()) {
            throw GradleException("The robot checks failed in ${failed.joinToString(", ")}. See ${summary.path}.")
        }
    }

    /**
     * Plays one cell in a process of its own.
     *
     * @param cell the cell
     * @param folder the folder of the cell
     * @param features the folder of the feature files
     * @return `true` if the cell passed
     */
    private fun play(cell: RobotCell, folder: File, features: File): Boolean {
        val loader = loaders[cell.loader] ?: throw GradleException("robotCheck has no run tasks for ${cell.loader}.")
        val integration = integrations[cell.integration] ?: throw GradleException("robotCheck has no files for ${cell.integration}.")
        folder.mkdirs()
        val plan = File(folder, "plan.json")
        RunPlan(
            cell, folder, loader.server.get().launchSpec(), loader.client.get().launchSpec(), integration.mods.files.toList(),
            addon.files.toList() + integration.addons.files, features, tags.get(), scenario.get(), rounds.get(),
        ).write(plan)

        logger.lifecycle("Robot check: the cell ${cell.name} starts.")
        val exitCode = execOperations.javaexec {
            classpath(runner)
            mainClass.set("robot.runner.MainKt")
            maxHeapSize = "256m"
            args(plan.path)
            isIgnoreExitValue = true
        }.exitValue

        val summary = File(folder, "summary.txt")
        if (!summary.isFile) {
            summary.writeText("FAIL ${cell.name}: the runner ended with exit code $exitCode and no report.\n")
        }

        return exitCode == 0 && summary.readText().startsWith("PASS")
    }

    /**
     * The files of an integration.
     *
     * @property mods the jars of the mod
     * @property addons the jars of the addons that read its screens
     */
    private data class IntegrationFiles(val mods: ConfigurableFileCollection, val addons: ConfigurableFileCollection)
}
