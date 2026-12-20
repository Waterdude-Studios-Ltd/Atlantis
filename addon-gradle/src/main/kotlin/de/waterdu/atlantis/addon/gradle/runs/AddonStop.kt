package de.waterdu.atlantis.addon.gradle.runs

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
 * saves its worlds, and waits until the server closes the RCON connection. If the server of the cell does not run, the
 * task passes and says so. [RunTarget.resolve] gives the order in which the task finds the cell.
 *
 * With `--all`, it stops each running server of the addon project: it sends `stop` to the server of each cell whose RCON
 * answers, also a cell that is no longer selected, and then waits for all of them.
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
     * The base of the ports of the cells, from [RunNetwork.basePort]. Defaults to 25600.
     */
    @get:Internal
    abstract val basePort: Property<Int>

    /**
     * The ID of the cell to stop, in place of the active cell.
     */
    @get:Internal
    @get:Option(option = "cell", description = "The ID of the cell whose server to stop, for example neoforge-pixelmon.")
    abstract val cell: Property<String>

    /**
     * Whether to stop the running server of each cell, in place of the active cell. Defaults to `false`.
     */
    @get:Internal
    @get:Option(option = "all", description = "Stops the running server of each cell.")
    abstract val all: Property<Boolean>

    /**
     * How long to wait for the server to stop, in seconds. Defaults to 120.
     */
    @get:Internal
    abstract val timeoutSeconds: Property<Int>

    init {
        timeoutSeconds.convention(DEFAULT_TIMEOUT_SECONDS)
        basePort.convention(RunNetwork.DEFAULT_BASE_PORT)
        all.convention(false)
    }

    /**
     * Sends `stop` and waits for the server, or each server with `--all`, to close the connection.
     *
     * @throws GradleException if both `--cell` and `--all` are given, the cell is not selected, no cell is active and
     *     several are selected, a server refuses the RCON password, or a server does not stop in time
     */
    @TaskAction
    fun stop() {
        if (all.get() && cell.isPresent) {
            throw GradleException("Use --cell or --all, not both.")
        }

        val directory = projectDirectory.get().asFile
        val targets = if (all.get()) {
            Cell.valid().map { RunTarget.of(directory, it.id, basePort.get()) }
        } else {
            listOf(RunTarget.resolve(directory, cell.orNull, activeRun.get().asFile, cells.get(), basePort.get()))
        }
        val stopping = targets.mapNotNull(::sendStop)
        if (stopping.isEmpty()) {
            val nothing = if (all.get()) "no server of the addon is running" else "${targets.single().description} is not running"
            logger.lifecycle("Nothing to stop: $nothing.")
            return
        }

        val deadline = System.currentTimeMillis() + timeoutSeconds.get() * MILLIS
        val failed = stopping.filterNot { (target, client) ->
            client.use { it.awaitClose((deadline - System.currentTimeMillis()).coerceAtLeast(1)) }.also { stopped ->
                if (stopped) {
                    logger.lifecycle("Stopped ${target.description}.")
                }
            }
        }

        if (failed.isNotEmpty()) {
            val names = failed.joinToString(" and ") { it.first.description }
            throw GradleException("${names.replaceFirstChar(Char::uppercaseChar)} did not stop in ${timeoutSeconds.get()} seconds.")
        }
    }

    /**
     * Sends `stop` to a server over RCON, if its RCON answers.
     *
     * @param target the server
     * @return the server and its RCON connection, which waits for the server to close it, or `null` if the server does
     *     not run
     * @throws GradleException if the server refuses the RCON password
     */
    private fun sendStop(target: RunTarget): Pair<RunTarget, RconClient>? {
        val rcon = target.rcon() ?: return null
        val client = try {
            RconClient(rcon.host, rcon.port)
        } catch (e: IOException) {
            return null
        }

        try {
            client.login(rcon.password)
        } catch (e: IOException) {
            client.close()
            throw GradleException("Could not log in over RCON to ${rcon.host}:${rcon.port}: ${e.message}", e)
        }

        runCatching { client.command("stop") }.onFailure { e -> logger.info("No answer to stop: ${e.message}") }
        logger.lifecycle("Stopping ${target.description}.")
        return target to client
    }

    private companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 120
        const val MILLIS = 1_000L
    }
}
