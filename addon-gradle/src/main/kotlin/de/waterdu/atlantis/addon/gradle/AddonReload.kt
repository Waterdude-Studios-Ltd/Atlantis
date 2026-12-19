package de.waterdu.atlantis.addon.gradle

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import java.io.IOException
import java.util.Properties

/**
 * Asks the running addon Server to apply the dev addon's new classes. It sends `atlantis trident <action> <id>` over
 * RCON, with the port and password that `prepareAddonRun` wrote to `server.properties`. RCON gets only the messages
 * that a command sends while it runs, so the task then sends `atlantis trident result <number>` until the change
 * completes, and fails if the change fails.
 */
@UntrackedTask(because = "it talks to a running server")
abstract class AddonReload : DefaultTask() {

    /**
     * The processed `addon.json`, which gives the addon ID.
     */
    @get:Internal
    abstract val metadata: RegularFileProperty

    /**
     * The `server.properties` of the addon Server run.
     */
    @get:Internal
    abstract val serverProperties: RegularFileProperty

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
     * How long to wait for the change to complete, in seconds. Defaults to 300.
     */
    @get:Internal
    abstract val timeoutSeconds: Property<Int>

    init {
        timeoutSeconds.convention(DEFAULT_TIMEOUT_SECONDS)
    }

    /**
     * Sends the command, logs the server's response, and waits for the result of the change.
     *
     * @throws GradleException if the action is invalid, RCON is not set up, the server cannot be reached, or the change
     *     does not start, fails or does not complete in time
     */
    @TaskAction
    fun reload() {
        val action = action.get()
        if (action !in ACTIONS) {
            throw GradleException("Invalid action '$action', expected one of ${ACTIONS.joinToString()}")
        }

        val id = (JsonSlurper().parse(metadata.get().asFile) as Map<*, *>)["id"] as String
        val properties = Properties()
        val file = serverProperties.get().asFile
        if (file.isFile) {
            file.reader().use(properties::load)
        }

        val password = properties.getProperty(RCON_PASSWORD)?.takeIf { it.isNotBlank() && properties.getProperty(ENABLE_RCON) == "true" }
            ?: throw GradleException("RCON isn't set up in ${file.path}. Run prepareAddonRun or start the addon Server run first")
        val port = properties.getProperty(RCON_PORT)?.trim()?.toIntOrNull() ?: DEFAULT_RCON_PORT

        val command = buildString {
            append("atlantis trident ").append(action).append(' ').append(id)

            if (force.get() && action != "hotswap") {
                append(" --force")
            }
        }
        try {
            RconClient(HOST, port).use { client ->
                client.login(password)
                logger.lifecycle("> /$command")
                val response = client.command(command).replace(FORMATTING, "").trim()
                if (response.isNotEmpty()) {
                    logger.lifecycle(response)
                }

                val number = CHANGE.find(response)?.groupValues?.get(1)
                    ?: throw GradleException("The server did not start the change: ${response.ifEmpty { "no response" }}")
                await(client, number)
            }
        } catch (e: IOException) {
            throw GradleException("Can't send '$command' over RCON to $HOST:$port. Is the addon Server run running? (${e.message})", e)
        }
    }

    /**
     * Sends `atlantis trident result <number>` until the change completes, and logs its result.
     *
     * @param client the logged-in RCON client
     * @param number the change number
     * @throws GradleException if the change fails, is unknown, or does not complete in time
     */
    private fun await(client: RconClient, number: String) {
        val command = "atlantis trident result $number"
        val deadline = System.nanoTime() + timeoutSeconds.get() * 1_000_000_000L
        val finished = Regex("Change #$number \\(\\w+\\) finished\\.")
        while (true) {
            Thread.sleep(POLL_MILLIS)
            val response = client.command(command).replace(FORMATTING, "").trim()
            when {
                response.contains(STILL_RUNNING) -> if (System.nanoTime() > deadline) {
                    throw GradleException("Change #$number is still running after ${timeoutSeconds.get()} seconds")
                }
                finished.containsMatchIn(response) -> {
                    logger.lifecycle(response)
                    return
                }
                else -> throw GradleException(response.ifEmpty { "No result for change #$number" })
            }
        }
    }

    /**
     * Constants of the task.
     */
    companion object {
        const val ENABLE_RCON = "enable-rcon"
        const val RCON_PORT = "rcon.port"
        const val RCON_PASSWORD = "rcon.password"
        const val DEFAULT_RCON_PORT = 25575

        /**
         * The default of [timeoutSeconds].
         */
        const val DEFAULT_TIMEOUT_SECONDS = 300

        /**
         * The address of the addon Server run, for RCON and for the addon Client run. It is the IPv4 loopback address,
         * because `localhost` can resolve to the IPv6 address `::1`, and RCON listens only on IPv4.
         */
        const val HOST = "127.0.0.1"
        private const val POLL_MILLIS = 250L
        private const val STILL_RUNNING = "is still running"
        private val ACTIONS = setOf("hotswap", "reinit", "reload")
        private val FORMATTING = Regex("§.")
        private val CHANGE = Regex("as change #(\\d+)")
    }
}
