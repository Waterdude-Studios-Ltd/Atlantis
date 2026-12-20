package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.UntrackedTask

/**
 * Records a cell as the active run in `build/addon/active-run`, which `addonReload` and `addonStop` use when no cell is
 * named. Only the server runs of the cell depend on it, so that the active cell is the cell whose server started last.
 * A prepare task, a client run or a build of the addon never changes it.
 *
 * Each selected cell has one of these tasks, `recordActiveRun<cell>`. A server run that is a Gradle task depends on it
 * with [recordBefore]. An IDE server run runs it as a Gradle task before it starts.
 */
@UntrackedTask(because = "it records which server starts")
abstract class RecordActiveRun : DefaultTask() {

    /**
     * The ID of the cell.
     */
    @get:Input
    abstract val cellId: Property<String>

    /**
     * The file that records the active cell.
     */
    @get:Internal
    abstract val activeRun: RegularFileProperty

    /**
     * Writes the ID of the cell to [activeRun].
     */
    @TaskAction
    fun record() {
        val file = activeRun.get().asFile
        file.parentFile.mkdirs()
        file.writeText("${cellId.get()}\n")
        logger.info("The active run is now the cell ${cellId.get()}.")
    }

    companion object {

        /**
         * Registers the task of a cell.
         *
         * @param project the addon project
         * @param cell the cell
         * @return the task
         */
        fun register(project: Project, cell: Cell): TaskProvider<RecordActiveRun> =
            project.tasks.register(RunNames.activeRunTask(cell), RecordActiveRun::class.java) {
                description = "Records the cell ${cell.displayName} as the active run, before its server starts."
                cellId.set(cell.id)
                activeRun.set(project.layout.buildDirectory.file(RunFolders.ACTIVE_RUN))
            }

        /**
         * Gives the path of the task of a cell, for a server run in any project of the build and for an IDE run.
         *
         * @param addonProject the addon project
         * @param cell the cell
         * @return the path, for example `:recordActiveRunFabricNone`
         */
        fun taskPath(addonProject: Project, cell: Cell): String = GenerateAddonIdeaRuns.taskPath(addonProject, RunNames.activeRunTask(cell))

        /**
         * Makes the task of a server run depend on the task that records its cell as the active run.
         *
         * @param addonProject the addon project, which has the task of the cell
         * @param cell the cell of the server
         * @param server the task of the server run, in any project of the build
         */
        fun recordBefore(addonProject: Project, cell: Cell, server: TaskProvider<*>) {
            val path = taskPath(addonProject, cell)
            server.configure { dependsOn(path) }
        }
    }
}
