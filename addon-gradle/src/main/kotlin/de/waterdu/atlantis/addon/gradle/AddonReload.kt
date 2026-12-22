package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.runs.RunNetwork
import de.waterdu.atlantis.addon.gradle.runs.RunTarget
import groovy.json.JsonSlurper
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
import java.net.SocketTimeoutException

/**
 * Asks the running addon server to apply the addon's new classes. It talks to the server of the active cell, which is
 * the cell whose server started last, or of the cell named with `--cell`; [RunTarget.resolve] gives the order. It sends
 * `atlantis trident <action> <id>` over RCON, with the address, port and password that the prepare task wrote to
 * `server.properties`. RCON gets only the messages that a command sends while it runs, so the task then sends
 * `atlantis trident result <number>` until the change completes, and fails if the change fails.
 */
@UntrackedTask(because = "it talks to a running server")
abstract class AddonReload : DefaultTask() {

    /**
     * The processed `addon.json`, which gives the addon ID.
     */
    @get:Internal
    abstract val metadata: RegularFileProperty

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
     * The base of the ports of the cells, from [de.waterdu.atlantis.addon.gradle.runs.RunNetwork.basePort]. Defaults
     * to 25600.
     */
    @get:Internal
    abstract val basePort: Property<Int>

    /**
     * The ID of the cell whose server reloads the addon, in place of the active cell.
     */
    @get:Internal
    @get:Option(option = "cell", description = "The ID of the cell whose server reloads the addon, for example neoforge-pixelmon.")
    abstract val cell: Property<String>

    /**
     * The Trident action: `hotswap`, `reinit` or `reload`. Defaults to `reload`.
     */
    @get:Internal
    @get:Option(option = "action", description = "The Trident action: hotswap, reinit or reload.")
    abstract val action: Property<String>

    /**
     * Whether to pass `--force`, so that Trident also reloads an addon that is not `reloadable`.
     */
    @get:Internal
    @get:Option(option = "force", description = "Reloads the addon even if it isn't reloadable.")
    abstract val force: Property<Boolean>

    /**
     * How long to wait for the server to start and complete the change, in seconds. Defaults to 300.
     */
    @get:Internal
    abstract val timeoutSeconds: Property<Int>

    init {
        timeoutSeconds.convention(DEFAULT_TIMEOUT_SECONDS)
        basePort.convention(RunNetwork.DEFAULT_BASE_PORT)
    }

    /**
     * Sends the command, logs the server's response, and waits for the result of the change.
     *
     * @throws GradleException if the action is invalid, the target cell is not clear, RCON is not set up, the server
     *     cannot be reached, or the change does not start, fails or does not complete in time
     */
    @TaskAction
    fun reload() {
        val action = action.get()
        if (action !in ACTIONS) {
            throw GradleException("Invalid action '$action', expected one of ${ACTIONS.joinToString()}")
        }

        val id = (JsonSlurper().parse(metadata.get().asFile) as Map<*, *>)["id"] as String
        val target = RunTarget.resolve(projectDirectory.get().asFile, cell.orNull, activeRun.get().asFile, cells.get(), basePort.get())
        val rcon = target.rcon()
            ?: throw GradleException("RCON isn't set up in ${target.serverProperties.path}. Start ${target.description} first.")

        val command = buildString {
            append("atlantis trident ").append(action).append(' ').append(id)

            if (force.get() && action != "hotswap") {
                append(" --force")
            }
        }
        val client = connect(target, rcon)
        try {
            client.use {
                logger.lifecycle("> /$command")
                val wait = Wait(target)
                val response = wait.send(client, command)
                if (response.isNotEmpty()) {
                    logger.lifecycle(response)
                }

                val number = CHANGE.find(response)?.groupValues?.get(1)
                    ?: throw GradleException("The server did not start the change: ${response.ifEmpty { "no response" }}")
                await(client, number, wait)
            }
        } catch (e: SocketTimeoutException) {
            throw GradleException("${target.description.replaceFirstChar(Char::uppercaseChar)} did not answer in ${timeoutSeconds.get()} seconds. The command was sent, so the change can still complete: see the log of the server.", e)
        } catch (e: IOException) {
            throw GradleException("The connection to ${target.description} broke after '$command' was sent: ${e.message}. See the log of the server.", e)
        }
    }

    /**
     * Connects to RCON and logs in.
     *
     * @param target the server
     * @param rcon the RCON settings of the server
     * @return the logged-in client
     * @throws GradleException if the server cannot be reached, refuses the password or does not answer
     */
    private fun connect(target: RunTarget, rcon: RunTarget.RconSettings): RconClient {
        var client: RconClient? = null
        try {
            client = RconClient(rcon.host, rcon.port)
            client.login(rcon.password)
            return client
        } catch (e: IOException) {
            client?.close()
            throw GradleException("Can't log in over RCON to ${rcon.host}:${rcon.port}. Is ${target.description} running? Nothing was sent. (${e.message})", e)
        }
    }

    /**
     * Sends `atlantis trident result <number>` until the change completes, and logs its result.
     *
     * @param client the logged-in RCON client
     * @param number the change number
     * @param wait the time that is left
     * @throws GradleException if the change fails, is unknown, or does not complete in time
     */
    private fun await(client: RconClient, number: String, wait: Wait) {
        val command = "atlantis trident result $number"
        val finished = Regex("Change #$number \\(\\w+\\) finished\\.")
        while (true) {
            Thread.sleep(POLL_MILLIS)
            wait.notice()
            if (wait.isOver()) {
                throw GradleException("Change #$number is still running after ${timeoutSeconds.get()} seconds")
            }

            val response = wait.send(client, command)
            when {
                response.contains(STILL_RUNNING) -> continue
                finished.containsMatchIn(response) -> {
                    logger.lifecycle(response)
                    return
                }
                else -> throw GradleException(response.ifEmpty { "No result for change #$number" })
            }
        }
    }

    /**
     * The time that one reload can take. It logs once, after 10 seconds, that the task still waits.
     *
     * @param target the server
     */
    private inner class Wait(private val target: RunTarget) {

        private val start = System.nanoTime()
        private val deadline = start + timeoutSeconds.get() * NANOS_PER_SECOND
        private var noticed = false

        /**
         * Tells if the time is over.
         *
         * @return `true` if it is
         */
        fun isOver(): Boolean = System.nanoTime() >= deadline

        /**
         * Logs that the task still waits, once, if it has waited for 10 seconds.
         */
        fun notice() {
            if (noticed || System.nanoTime() - start < NOTICE_SECONDS * NANOS_PER_SECOND) {
                return
            }

            noticed = true
            logger.lifecycle("Still waiting for ${target.description}, for up to ${timeoutSeconds.get()} seconds.")
        }

        /**
         * Sends a command and waits for its answer for the time that is left, because a server that applies a change
         * answers only after it.
         *
         * @param client the logged-in RCON client
         * @param command the command
         * @return the answer, without formatting codes
         */
        fun send(client: RconClient, command: String): String {
            val left = ((deadline - System.nanoTime()) / NANOS_PER_MILLI).coerceIn(1, Int.MAX_VALUE.toLong())
            return client.command(command, left.toInt(), ::notice).replace(FORMATTING, "").trim()
        }
    }

    /**
     * Constants of the task.
     */
    companion object {
        const val ENABLE_RCON = RunTarget.ENABLE_RCON
        const val RCON_PORT = RunTarget.RCON_PORT
        const val RCON_PASSWORD = RunTarget.RCON_PASSWORD

        /**
         * The default of [timeoutSeconds].
         */
        const val DEFAULT_TIMEOUT_SECONDS = 300

        private const val POLL_MILLIS = 250L
        private const val NOTICE_SECONDS = 10L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val STILL_RUNNING = "is still running"
        private val ACTIONS = setOf("hotswap", "reinit", "reload")
        private val FORMATTING = Regex("§.")
        private val CHANGE = Regex("as change #(\\d+)")
    }
}
