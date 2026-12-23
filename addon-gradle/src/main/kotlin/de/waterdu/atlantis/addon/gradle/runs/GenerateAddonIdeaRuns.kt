package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.UntrackedTask
import java.io.File

/**
 * Writes the IntelliJ run configurations of the runs that are Gradle tasks, such as the Loom production runs of Fabric
 * × Cobblemon and the Arclight servers, into `.idea/runConfigurations`. As Loom does for its runs, it writes only the
 * files that are missing, so that changes that the author makes in the IDE stay. It also makes the game folders of the
 * runs, because IntelliJ does not start a run whose working folder is missing.
 *
 * At its first run in a project, it deletes [OLD_RUN_CONFIGURATIONS]: `Addon_Server.xml` and `Addon_Client.xml`, the
 * run configurations of the plugin before cells, `Tine_Server.xml` and `Tine_Client.xml`, the names that the plugin
 * gave them before Tines were renamed to addons, and the run configurations of the cells with a lowercase "addon", such
 * as `addon_Server__Fabric__None_.xml`, which earlier builds of 10.0.0 wrote. Loom never writes over a run
 * configuration, and the old files name modules, tasks or names that no longer exist. It records the deleted names in a
 * marker file in the build folder, so that until a `clean` deletes the marker, it does not delete a run configuration
 * that the author makes later with one of these names. It matches the names with their case, also on a file system
 * that ignores case.
 *
 * It records each run configuration that it or Loom writes for the runs of the cells, with a hash of its content, in
 * [trackedRuns]. At a later run, it deletes the recorded run configurations of cells that are no longer selected, if
 * their content did not change since then. It never deletes a run configuration that it did not write or that the
 * author changed, in the IDE too.
 *
 * Loom writes only missing run configurations. So that a client run of Loom gets a new address or a new module, such as
 * the module `addonRunClient` in place of the `addonRun` of an older plugin, it deletes an unchanged one that joins
 * another address ([quickPlay]) or runs another module ([modules]), and Loom writes it again. It keeps a changed one,
 * with a message that says to delete it.
 *
 * It adds Gradle tasks to the "before launch" steps of the run configurations that Loom writes, where [beforeRuns] asks
 * for them, such as the prepare task and [RecordActiveRun] for a server run, or the prepare task of an Arclight Fabric
 * cell for its client run. It does this for the files that exist when it runs, and again after Loom's `ideaSyncTask`
 * has written new files. A step that is already there is not added again, and a step of the plugin with fewer of the
 * tasks gets the others.
 *
 * Loom's `ideaSyncTask`, which runs at each IntelliJ sync, depends on this task.
 */
@UntrackedTask(because = "it writes only missing files, which the IDE can change")
abstract class GenerateAddonIdeaRuns : DefaultTask() {

    /**
     * The `.idea/runConfigurations` folder of the root project.
     */
    @get:Internal
    abstract val runConfigurations: DirectoryProperty

    /**
     * The file that records which of [OLD_RUN_CONFIGURATIONS] are deleted.
     */
    @get:Internal
    abstract val oldRunsRemoved: RegularFileProperty

    /**
     * The file that records the run configurations that the plugin and Loom wrote for the runs of the cells, with a
     * hash of their content. It is in the `.gradle` folder of the root project, so that `clean` keeps it.
     */
    @get:Internal
    abstract val trackedRuns: RegularFileProperty

    /**
     * The path of the project in the IDE, relative to the root project, or an empty string for the root project.
     */
    @get:Input
    abstract val projectPath: Property<String>

    /**
     * The runs that are Gradle tasks: the task path by the name of the run in the IDE.
     */
    @get:Input
    abstract val gradleRuns: MapProperty<String, String>

    /**
     * The Gradle tasks to run before a run that Loom writes: the task paths, joined by spaces, by the file name of its
     * run configuration.
     */
    @get:Input
    abstract val beforeRuns: MapProperty<String, String>

    /**
     * The file names of the run configurations that Loom writes for the runs of the selected cells.
     */
    @get:Input
    abstract val loomRuns: ListProperty<String>

    /**
     * The address that a client run that Loom writes joins, `host:port`, by the file name of its run configuration.
     */
    @get:Input
    abstract val quickPlay: MapProperty<String, String>

    /**
     * The IntelliJ module of each client run that Loom writes, by the file name of its run configuration.
     */
    @get:Input
    abstract val modules: MapProperty<String, String>

    /**
     * The game folders of the runs, which the task makes if they are missing.
     */
    @get:Internal
    abstract val gameFolders: ListProperty<File>

    init {
        gradleRuns.convention(emptyMap())
        beforeRuns.convention(emptyMap())
        loomRuns.convention(emptyList())
        quickPlay.convention(emptyMap())
        modules.convention(emptyMap())
        gameFolders.convention(emptyList())
    }

    /**
     * Deletes the old run configurations once, those of cells that are no longer selected and the client runs that
     * run an old module or join an old address, writes the missing run configurations and makes the game folders.
     */
    @TaskAction
    fun generate() {
        val folder = runConfigurations.get().asFile
        removeOldRunConfigurations(folder)

        val tracked = TrackedRuns.read(trackedRuns.get().asFile)
        val expected = gradleRuns.get().keys.map(::fileName).toSet() + loomRuns.get()
        tracked.removeStale(folder, expected).forEach { (file, result) ->
            val name = "${file.name}, the run configuration of a cell that is no longer selected"
            when (result) {
                TrackedRuns.StaleRun.DELETED -> logger.lifecycle("Deleted $name.")
                TrackedRuns.StaleRun.KEPT_CHANGED -> logger.lifecycle("Kept $name, because it changed after the addon plugin wrote it.")
                TrackedRuns.StaleRun.KEPT_UNKNOWN -> logger.lifecycle("Kept $name, because an earlier sync ended before the addon plugin recorded its content. Delete it if you did not change it.")
            }
        }

        removeOldModules(folder, tracked)
        removeOldAddresses(folder, tracked)

        gradleRuns.get().forEach { (name, task) ->
            val file = folder.resolve(fileName(name))
            if (!file.exists()) {
                folder.mkdirs()
                file.writeText(gradleRunXml(name, task, projectPath.get()))
                tracked.record(file)
            }
        }

        loomRuns.get().filterNot { folder.resolve(it).exists() }.forEach(tracked::expect)
        gameFolders.get().forEach { it.mkdirs() }
        addBeforeRuns(folder, beforeRuns.get(), projectPath.get(), tracked)
        tracked.write()
    }

    /**
     * Deletes each client run of [modules] that runs another IntelliJ module than its source set, if it did not change
     * since the plugin recorded it, so that Loom writes it again with the module. A client run that the author changed
     * stays, with a message that says to delete it.
     *
     * @param folder the `.idea/runConfigurations` folder
     * @param tracked the run configurations that the plugin and Loom wrote
     */
    private fun removeOldModules(folder: File, tracked: TrackedRuns) {
        modules.get().forEach { (fileName, module) ->
            val file = exactFile(folder, fileName) ?: return@forEach
            val current = MODULE.find(file.readText())?.groupValues?.get(1) ?: return@forEach
            if (current == module) {
                return@forEach
            }

            if (tracked.isUnchanged(file)) {
                file.delete()
                logger.lifecycle("Deleted ${file.name}, which runs the module $current, so that Loom writes it again with $module.")
            } else {
                logger.lifecycle("${file.name} runs the module $current, but the client runs $module. Delete it and sync again, or change its module.")
            }
        }
    }

    /**
     * Deletes each client run of [quickPlay] that joins another address than its cell's, if it did not change since the
     * plugin recorded it, so that Loom writes it again with the new address. Loom writes only missing run
     * configurations. A client run that the author changed stays, with a message that says to delete it.
     *
     * @param folder the `.idea/runConfigurations` folder
     * @param tracked the run configurations that the plugin and Loom wrote
     */
    private fun removeOldAddresses(folder: File, tracked: TrackedRuns) {
        quickPlay.get().forEach { (fileName, address) ->
            val file = exactFile(folder, fileName) ?: return@forEach
            val current = QUICK_PLAY.find(file.readText())?.groupValues?.get(1) ?: return@forEach
            if (current == address) {
                return@forEach
            }

            if (tracked.isUnchanged(file)) {
                file.delete()
                logger.lifecycle("Deleted ${file.name}, which joined $current, so that Loom writes it again with $address.")
            } else {
                logger.lifecycle("${file.name} joins $current, but the server of its cell is on $address. Delete it and sync again, or change its program arguments.")
            }
        }
    }

    /**
     * Deletes the files of [OLD_RUN_CONFIGURATIONS] that the marker does not list yet, and adds them to the marker. It
     * matches the names with their case.
     *
     * @param folder the `.idea/runConfigurations` folder
     */
    private fun removeOldRunConfigurations(folder: File) {
        val marker = oldRunsRemoved.get().asFile
        val handled = if (marker.isFile) removedNames(marker.readLines()) else emptySet()
        val pending = OLD_RUN_CONFIGURATIONS.filterNot { it in handled }
        if (pending.isEmpty()) {
            return
        }

        pending.mapNotNull { exactFile(folder, it) }.forEach { file ->
            file.delete()
            logger.lifecycle("Deleted ${file.name}, an old run configuration of the addon plugin.")
        }

        marker.parentFile.mkdirs()
        marker.writeText((handled + pending).joinToString("\n", postfix = "\n"))
    }

    companion object {

        /**
         * The name of the task.
         */
        const val NAME = "generateAddonIdeaRuns"

        /**
         * The run configurations of the plugin before cells, with the names of the addon plugin and of the Tine plugin
         * before the rename, and the run configurations of the cells with a lowercase "addon", which earlier builds of
         * 10.0.0 wrote.
         */
        val OLD_RUN_CONFIGURATIONS: List<String> = listOf("Addon_Server.xml", "Addon_Client.xml", "Tine_Server.xml", "Tine_Client.xml") +
            Cell.valid().flatMap { cell -> listOf(fileName("addon Server (${cell.displayName})"), fileName("addon Client (${cell.displayName})")) }

        /**
         * Registers the task in an addon project and makes Loom's `ideaSyncTask` depend on it.
         *
         * @param project the addon project
         * @return the task
         */
        fun register(project: Project): TaskProvider<GenerateAddonIdeaRuns> {
            val root = project.rootProject.layout.projectDirectory
            val task = project.tasks.register(NAME, GenerateAddonIdeaRuns::class.java) {
                group = "ide"
                description = "Writes the IntelliJ run configurations of the addon runs that are Gradle tasks, and deletes the run configurations of the addon plugin before cells once."
                runConfigurations.set(root.dir(".idea/runConfigurations"))
                oldRunsRemoved.set(project.layout.buildDirectory.file(OLD_RUNS_MARKER))
                trackedRuns.set(root.file(trackedRunsPath(project)))
                projectPath.set(project.rootDir.toPath().relativize(project.projectDir.toPath()).toString().replace(File.separatorChar, '/'))
            }
            val folder = root.dir(".idea/runConfigurations").asFile
            val tracking = root.file(trackedRunsPath(project)).asFile
            val beforeRuns = task.flatMap { it.beforeRuns }
            val projectPath = task.flatMap { it.projectPath }
            project.tasks.matching { it.name == IDEA_SYNC_TASK }.configureEach {
                dependsOn(task)
                doLast {
                    val tracked = TrackedRuns.read(tracking)
                    addBeforeRuns(folder, beforeRuns.get(), projectPath.get(), tracked)
                    tracked.recordExpected(folder)
                    tracked.write()
                }
            }
            return task
        }

        /**
         * Gives the path of the file of [trackedRuns] of a project, relative to the root project.
         *
         * @param project the addon project
         * @return the path, for example `.gradle/addon-runs/run-configurations.properties`
         */
        private fun trackedRunsPath(project: Project): String {
            val suffix = if (project == project.rootProject) "" else "-" + project.path.trim(':').replace(':', '-')
            return ".gradle/addon-runs/run-configurations$suffix.properties"
        }

        /**
         * Reads the names that a marker of [removeOldRunConfigurations] lists. The marker has one name per line. The
         * marker of a plugin before the lowercase names were added has one line, such as `Addon_Server.xml, Tine_Client.xml
         * are deleted.`.
         *
         * @param lines the lines of the marker
         * @return the names
         */
        internal fun removedNames(lines: List<String>): Set<String> = lines.flatMap { line ->
            if (line.endsWith(LEGACY_MARKER_SUFFIX)) line.removeSuffix(LEGACY_MARKER_SUFFIX).split(", ") else listOf(line)
        }.map(String::trim).filter(String::isNotEmpty).toSet()

        /**
         * Gives a file of a folder whose name matches with its case, also on a file system that ignores case.
         *
         * @param folder the folder
         * @param name the name of the file
         * @return the file, or `null` if the folder has no file with exactly this name
         */
        internal fun exactFile(folder: File, name: String): File? =
            if (folder.list().orEmpty().contains(name)) folder.resolve(name).takeIf { it.isFile } else null

        /**
         * Adds Gradle tasks to the "before launch" steps of existing run configurations, if they are not there yet. A
         * run configuration that [tracked] records and that did not change gets its new hash.
         *
         * @param folder the `.idea/runConfigurations` folder
         * @param beforeRuns the task paths, joined by spaces, by the file name of the run configuration
         * @param projectPath the path of the project, relative to the root project
         * @param tracked the run configurations that the plugin and Loom wrote
         */
        internal fun addBeforeRuns(folder: File, beforeRuns: Map<String, String>, projectPath: String, tracked: TrackedRuns) {
            beforeRuns.forEach { (fileName, task) ->
                val file = folder.resolve(fileName)
                if (file.isFile) {
                    val xml = file.readText()
                    val patched = withBeforeRun(xml, task, projectPath)
                    if (patched != xml) {
                        val unchanged = tracked.isUnchanged(file)
                        file.writeText(patched)
                        if (unchanged) {
                            tracked.record(file)
                        }
                    }
                }
            }
        }

        /**
         * Adds a Gradle step with tasks to the "before launch" steps of a run configuration. A Gradle step that has
         * some of the tasks and no other, such as the step of an older plugin, gets all of them in place of a new step.
         *
         * @param xml the run configuration
         * @param task the paths of the tasks, joined by spaces, in the order to run them
         * @param projectPath the path of the project, relative to the root project
         * @return the run configuration with the step, or [xml] if it has the step already
         */
        internal fun withBeforeRun(xml: String, task: String, projectPath: String): String {
            val wanted = task.split(' ').filter(String::isNotEmpty).map(::escape)
            val steps = OPTION.findAll(xml).filter { "name=\"$GRADLE_BEFORE_RUN\"" in it.value }.toList()
            if (steps.any { tasksOf(it.value) == wanted }) {
                return xml
            }

            val older = steps.firstOrNull { step -> tasksOf(step.value).let { it.isNotEmpty() && wanted.containsAll(it) } }
            if (older != null) {
                return xml.replaceRange(older.range, older.value.replace(TASKS, "tasks=\"${escape(task)}\""))
            }

            val step = "<option name=\"$GRADLE_BEFORE_RUN\" enabled=\"true\" tasks=\"${escape(task)}\" externalProjectPath=\"${escape(externalPath(projectPath))}\" vmOptions=\"\" scriptParameters=\"\" />"
            val end = xml.indexOf("</method>")
            if (end >= 0) {
                return xml.substring(0, end) + "  $step\n    " + xml.substring(end)
            }

            val configurationEnd = xml.indexOf("</configuration>")
            require(configurationEnd >= 0) { "The run configuration has no configuration element." }
            return xml.substring(0, configurationEnd) + "  <method v=\"2\">\n      $step\n    </method>\n  " + xml.substring(configurationEnd)
        }

        /**
         * Gives the tasks of a Gradle step of a run configuration.
         *
         * @param option the `option` element of the step
         * @return the escaped task paths, in order
         */
        private fun tasksOf(option: String): List<String> = TASKS.find(option)?.groupValues?.get(1)?.split(' ')?.filter(String::isNotEmpty).orEmpty()

        /**
         * Gives the `externalProjectPath` of a Gradle task of a project in a run configuration.
         *
         * @param projectPath the path of the project, relative to the root project
         * @return the path, from `$PROJECT_DIR$`
         */
        private fun externalPath(projectPath: String): String = if (projectPath.isEmpty()) "\$PROJECT_DIR\$" else "\$PROJECT_DIR\$/$projectPath"

        /**
         * Gives the path of a task of a project, as IntelliJ runs it from the root project.
         *
         * @param project the project of the task
         * @param name the name of the task
         * @return the path, for example `:runAddonServerFabricCobblemon`
         */
        fun taskPath(project: Project, name: String): String = if (project == project.rootProject) ":$name" else "${project.path}:$name"

        /**
         * Gives the IntelliJ module of a source set, as Loom names it in its run configurations: the names of the
         * project and its parents and the name of the source set, joined by dots, with each space replaced by `_`.
         *
         * @param project the project of the source set
         * @param sourceSet the source set
         * @return the module, for example `example-addon.addonRunClient`
         */
        fun moduleName(project: Project, sourceSet: SourceSet): String =
            (generateSequence(project) { it.parent }.toList().reversed().map { it.name } + sourceSet.name).joinToString(".").replace(' ', '_')

        /**
         * Gives the file name of a run configuration, as Loom makes it: each character that is not a letter, a digit,
         * `$` or `_` becomes `_`.
         *
         * @param name the name of the run
         * @return the file name
         */
        internal fun fileName(name: String): String = name.replace(Regex("[^a-zA-Z0-9\$_]"), "_") + ".xml"

        /**
         * Gives the file name of a run configuration that Loom writes. In a subproject, Loom adds the project path to the
         * end of the name.
         *
         * @param project the project of the run
         * @param name the name of the run
         * @return the file name, for example `Addon_Server__Fabric__None____addon__addon.xml` in the project `:addon`
         */
        internal fun loomFileName(project: Project, name: String): String {
            val suffix = if (project == project.rootProject) "" else project.path.replace(':', '_')
            return fileName(name).removeSuffix(".xml") + suffix + ".xml"
        }

        /**
         * Gives the XML of an IntelliJ Gradle run configuration.
         *
         * @param name the name of the run
         * @param task the path of the task
         * @param projectPath the path of the project, relative to the root project
         * @return the XML
         */
        internal fun gradleRunXml(name: String, task: String, projectPath: String): String {
            val externalPath = externalPath(projectPath)
            return """
                |<component name="ProjectRunConfigurationManager">
                |  <configuration default="false" name="${escape(name)}" type="GradleRunConfiguration" factoryName="Gradle">
                |    <ExternalSystemSettings>
                |      <option name="executionName" />
                |      <option name="externalProjectPath" value="${escape(externalPath)}" />
                |      <option name="externalSystemIdString" value="GRADLE" />
                |      <option name="scriptParameters" value="" />
                |      <option name="taskDescriptions">
                |        <list />
                |      </option>
                |      <option name="taskNames">
                |        <list>
                |          <option value="${escape(task)}" />
                |        </list>
                |      </option>
                |      <option name="vmOptions" />
                |    </ExternalSystemSettings>
                |    <ExternalSystemDebugServerProcess>true</ExternalSystemDebugServerProcess>
                |    <ExternalSystemReattachDebugProcess>true</ExternalSystemReattachDebugProcess>
                |    <DebugAllEnabled>false</DebugAllEnabled>
                |    <RunAsTest>false</RunAsTest>
                |    <method v="2" />
                |  </configuration>
                |</component>
                |""".trimMargin()
        }

        /**
         * Escapes a value for an XML attribute.
         *
         * @param value the value
         * @return the escaped value
         */
        private fun escape(value: String): String =
            value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        private const val IDEA_SYNC_TASK = "ideaSyncTask"
        private const val GRADLE_BEFORE_RUN = "Gradle.BeforeRunTask"
        private val OPTION = Regex("<option [^>]*>")
        private val TASKS = Regex("tasks=\"([^\"]*)\"")
        private val MODULE = Regex("<module name=\"([^\"]*)\"\\s*/>")
        private val QUICK_PLAY = Regex("--quickPlayMultiplayer\\s+([^\\s\"&]+)")
        private const val OLD_RUNS_MARKER = "addon/old-run-configurations-removed"
        private const val LEGACY_MARKER_SUFFIX = " are deleted."
    }
}
