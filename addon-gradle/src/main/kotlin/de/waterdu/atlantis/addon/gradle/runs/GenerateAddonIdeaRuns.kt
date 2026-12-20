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
 * run configurations of the plugin before cells, and `Tine_Server.xml` and `Tine_Client.xml`, the names that the plugin
 * gave them before Tines were renamed to addons. Loom never writes over a run configuration, and the old files name
 * modules and tasks that no longer exist. It then records this in a marker file, so that it never deletes a run
 * configuration that the author makes later with one of these names.
 *
 * It adds a Gradle task to the "before launch" steps of the run configurations that Loom writes, where [beforeRuns]
 * asks for one, such as [RecordActiveRun] for a server run or the prepare task of an Arclight Fabric cell for its client
 * run. It does this for the files that exist when it runs, and again after Loom's `ideaSyncTask` has written new
 * files. A step that is already there is not added again.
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
     * The file that records that the old run configurations are deleted.
     */
    @get:Internal
    abstract val oldRunsRemoved: RegularFileProperty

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
     * The Gradle task to run before a run that Loom writes: the task path by the file name of its run configuration.
     */
    @get:Input
    abstract val beforeRuns: MapProperty<String, String>

    /**
     * The game folders of the runs, which the task makes if they are missing.
     */
    @get:Internal
    abstract val gameFolders: ListProperty<File>

    init {
        gradleRuns.convention(emptyMap())
        beforeRuns.convention(emptyMap())
        gameFolders.convention(emptyList())
    }

    /**
     * Deletes the old run configurations once, writes the missing run configurations and makes the game folders.
     */
    @TaskAction
    fun generate() {
        val folder = runConfigurations.get().asFile
        val marker = oldRunsRemoved.get().asFile
        if (!marker.isFile) {
            OLD_RUN_CONFIGURATIONS.map(folder::resolve).filter { it.isFile }.forEach { file ->
                file.delete()
                logger.lifecycle("Deleted ${file.name}, an old run configuration of the addon plugin.")
            }
            marker.parentFile.mkdirs()
            marker.writeText("${OLD_RUN_CONFIGURATIONS.joinToString()} are deleted.\n")
        }

        gradleRuns.get().forEach { (name, task) ->
            val file = folder.resolve(fileName(name))
            if (!file.exists()) {
                folder.mkdirs()
                file.writeText(gradleRunXml(name, task, projectPath.get()))
            }
        }
        gameFolders.get().forEach { it.mkdirs() }
        addBeforeRuns(folder, beforeRuns.get(), projectPath.get())
    }

    companion object {

        /**
         * The name of the task.
         */
        const val NAME = "generateAddonIdeaRuns"

        /**
         * The run configurations of the plugin before cells, with the names of the addon plugin and of the Tine plugin
         * before the rename.
         */
        val OLD_RUN_CONFIGURATIONS: List<String> = listOf(
            "Addon_Server.xml",
            "Addon_Client.xml",
            "Tine_Server.xml",
            "Tine_Client.xml"
        )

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
                projectPath.set(project.rootDir.toPath().relativize(project.projectDir.toPath()).toString().replace(File.separatorChar, '/'))
            }
            val folder = root.dir(".idea/runConfigurations").asFile
            val beforeRuns = task.flatMap { it.beforeRuns }
            val projectPath = task.flatMap { it.projectPath }
            project.tasks.matching { it.name == IDEA_SYNC_TASK }.configureEach {
                dependsOn(task)
                doLast { addBeforeRuns(folder, beforeRuns.get(), projectPath.get()) }
            }
            return task
        }

        /**
         * Adds a Gradle task to the "before launch" steps of existing run configurations, if it is not there yet.
         *
         * @param folder the `.idea/runConfigurations` folder
         * @param beforeRuns the task path by the file name of the run configuration
         * @param projectPath the path of the project, relative to the root project
         */
        internal fun addBeforeRuns(folder: File, beforeRuns: Map<String, String>, projectPath: String) {
            beforeRuns.forEach { (fileName, task) ->
                val file = folder.resolve(fileName)
                if (file.isFile) {
                    val xml = file.readText()
                    val patched = withBeforeRun(xml, task, projectPath)
                    if (patched != xml) {
                        file.writeText(patched)
                    }
                }
            }
        }

        /**
         * Adds a Gradle task to the "before launch" steps of a run configuration.
         *
         * @param xml the run configuration
         * @param task the path of the task
         * @param projectPath the path of the project, relative to the root project
         * @return the run configuration with the step, or [xml] if it has the step already
         */
        internal fun withBeforeRun(xml: String, task: String, projectPath: String): String {
            val name = "name=\"$GRADLE_BEFORE_RUN\""
            val tasks = "tasks=\"${escape(task)}\""
            if (OPTION.findAll(xml).any { name in it.value && tasks in it.value }) {
                return xml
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
         * Gives the file name of a run configuration, as Loom makes it: each character that is not a letter, a digit,
         * `$` or `_` becomes `_`.
         *
         * @param name the name of the run
         * @return the file name
         */
        internal fun fileName(name: String): String = name.replace(Regex("[^a-zA-Z0-9\$_]"), "_") + ".xml"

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
        private const val OLD_RUNS_MARKER = "addon/old-run-configurations-removed"
    }
}
