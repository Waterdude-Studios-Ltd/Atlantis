package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonReload
import de.waterdu.atlantis.addon.gradle.RconClient
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import java.io.IOException

/**
 * Stops the server of the active cell, or of the cell named with `--cell`, over RCON. It sends `stop`, so the server
 * saves its worlds, and waits until the server closes the RCON connection. If no server runs, the task passes and says
 * so. [RunTarget.resolve] gives the order in which the task finds the server.
 */
@UntrackedTask(because = "it talks to a running server")
abstract class AddonStop : DefaultTask() {

    /**
     * The folder of the addon project.
     */
    @get:Internal
    abstract val projectDirectory: DirectoryProperty

    /**
     * The IDs of the selected cells, read at configuration time.
     */
    @get:Internal
    abstract val cells: SetProperty<String>

    /**
     * The file that records the active cell.
     */
    @get:Internal
    abstract val activeRun: RegularFileProperty

    /**
     * The `server.properties` of the addon Server run before cells, if the build has that run.
     */
    @get:Internal
    abstract val legacyServerProperties: RegularFileProperty

    /**
     * The ID of the cell to stop, in place of the active cell.
     */
    @get:Internal
    @get:Option(option = "cell", description = "The ID of the cell whose server to stop, for example neoforge-pixelmon.")
    abstract val cell: Property<String>

    /**
     * How long to wait for the server to stop, in seconds. Defaults to 120.
     */
    @get:Internal
    abstract val timeoutSeconds: Property<Int>

    init {
        timeoutSeconds.convention(DEFAULT_TIMEOUT_SECONDS)
    }

    /**
     * Sends `stop` and waits for the server to close the connection.
     *
     * @throws GradleException if the cell is not selected, the server refuses the RCON password, or the server does
     *     not stop in time
     */
    @TaskAction
    fun stop() {
        val target = RunTarget.resolve(projectDirectory.get().asFile, cell.orNull, activeRun.get().asFile, cells.get(), legacyServerProperties.orNull?.asFile)
        if (target == null) {
            logger.lifecycle("Nothing to stop: no addon run is active. Name a cell with --cell.")
            return
        }

        val rcon = target.rcon()
        if (rcon == null) {
            logger.lifecycle("Nothing to stop: ${target.description} is not running.")
            return
        }

        val client = try {
            RconClient(AddonReload.HOST, rcon.port)
        } catch (e: IOException) {
            logger.lifecycle("Nothing to stop: ${target.description} is not running.")
            return
        }

        client.use {
            try {
                it.login(rcon.password)
            } catch (e: IOException) {
                throw GradleException("Could not log in over RCON to ${AddonReload.HOST}:${rcon.port}: ${e.message}", e)
            }

            runCatching { it.command("stop") }.onFailure { e -> logger.info("No answer to stop: ${e.message}") }
            logger.lifecycle("Stopping ${target.description}.")
            if (!it.awaitClose(timeoutSeconds.get() * MILLIS)) {
                throw GradleException("${target.description.replaceFirstChar(Char::uppercaseChar)} did not stop in ${timeoutSeconds.get()} seconds.")
            }
        }

        logger.lifecycle("Stopped ${target.description}.")
    }

    private companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 120
        const val MILLIS = 1_000L
    }
}
