package robot

import com.google.gson.JsonObject
import games.CONSOLE_LOG
import games.GameLog
import games.ProcessStarter
import games.RunningProcess
import games.isServerStarted
import games.newestCrashReport
import games.withArgs
import games.withSystemProperties
import games.withUsername
import games.SERVER_PORT
import java.io.File
import java.io.IOException

/**
 * The server and the client that all scenarios of a cell share. It starts them, watches them, and lets the steps wait for a
 * state. A step never waits for a fixed time.
 *
 * The parts are apart, so that a cell can later stop and start one side in a scenario, add a second client with its own
 * name and port, or have no server process: [startServer], [startClient] and [stop].
 *
 * @property plan the plan of the cell
 * @property processes starts the processes
 * @property connections connects to them
 * @property log gets a line for each part of the start
 * @property note gets what a reader of the report must know
 * @property clock gives the current time in milliseconds
 * @property sleep waits for a number of milliseconds
 */
class GameSession(
    private val plan: RunPlan,
    private val processes: ProcessStarter,
    private val connections: Connections,
    private val log: GameLog,
    private val note: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    private val running = linkedMapOf<String, RunningProcess>()
    private lateinit var console: ServerConsole
    private lateinit var robot: RobotLink

    /**
     * Starts the server and the client, and waits until the player is in the world.
     *
     * @throws CheckFailure if a game does not start, or if the client does not join
     */
    fun start() {
        val start = clock()
        startServer()
        log.info("the server is ready after ${(clock() - start) / 1000} s.")

        var tries = 1
        while (true) {
            val reason = startClient() ?: break
            val known = plan.cell.integration.knownJoinError(File(folder(CLIENT), CONSOLE_LOG).readText())
            if (known == null || tries == JOIN_TRIES) {
                throw CheckFailure("The client did not join: $reason Its console is ${File(folder(CLIENT), CONSOLE_LOG)}.")
            }

            running.remove(CLIENT)?.stop()
            val kept = File(folder(CLIENT), "console-join-$tries.log")
            File(folder(CLIENT), CONSOLE_LOG).renameTo(kept)
            note("Join $tries failed and was tried again: $known. See ${kept.relativeTo(plan.folder)}.")
            tries++
        }
        log.info("the player is in the world after ${(clock() - start) / 1000} s.")
    }

    /**
     * Starts the server, waits for the end of its start, and gives it the commands for a quiet world.
     */
    private fun startServer() {
        running[SERVER] = processes.start(SERVER, plan.server, folder(SERVER))
        await("the start of the server", START_SECONDS, { isServerStarted(folder(SERVER)) }, { it }, { "It still starts" })
        console = connect(SERVER) { connections.console(folder(SERVER)) }
        (QUIET_WORLD + plan.cell.integration.commands).forEach(console::run)
    }

    /**
     * Starts the client and waits until it joined or was disconnected.
     *
     * @return `null` if the player is in the world, or the reason of the disconnection
     */
    private fun startClient(): String? {
        val spec = plan.client.withSystemProperties(mapOf(PORT_PROPERTY to ROBOT_PORT.toString()))
            .withUsername(PLAYER)
            .withArgs("--width", WIDTH, "--height", HEIGHT, "--quickPlayMultiplayer", "localhost:$SERVER_PORT")
        running[CLIENT] = processes.start(CLIENT, spec, folder(CLIENT))
        robot = connect(CLIENT) { connections.robot(ROBOT_PORT) }

        val sight = await("the world", START_SECONDS, ::client, { (it.inWorld && !it.loading) || it.disconnected.isNotEmpty() }, { "The client shows the screen '${it.screen}'" })
        return sight.disconnected.ifEmpty { null }
    }

    /**
     * Connects to a game as soon as it listens.
     *
     * @param name the name of the process
     * @param connection makes the connection
     * @return the connection
     */
    private fun <T : Any> connect(name: String, connection: () -> T): T {
        var error = ""
        val attempt = {
            try {
                connection()
            } catch (e: IOException) {
                error = e.message.orEmpty()
                null
            }
        }

        return await("the connection to the $name", START_SECONDS, attempt, { it != null }, { "It does not listen ($error)" })!!
    }

    /**
     * Waits until a value is right.
     *
     * @param what what the step waits for
     * @param seconds the longest wait
     * @param read reads the value
     * @param met tells if the value is right
     * @param actual describes a wrong value in a sentence without its period
     * @return the right value
     * @throws CheckFailure if the value does not get right in time, or if a game ended
     */
    fun <T> await(what: String, seconds: Long, read: () -> T, met: (T) -> Boolean, actual: (T) -> String): T {
        val end = clock() + seconds * 1000
        while (true) {
            requireRunning()
            val value = read()
            if (met(value)) {
                return value
            }
            if (clock() >= end) {
                throw CheckFailure("Waited $seconds s for $what. ${actual(value)}.")
            }

            sleep(POLL_MILLIS)
        }
    }

    /**
     * Waits until the player sees something.
     *
     * @param what what the step waits for
     * @param actual describes what the player sees instead, in a sentence without its period
     * @param seconds the longest wait
     * @param met tells if the player sees it
     * @return what the player sees
     */
    fun awaitClient(what: String, actual: (Sight) -> String, seconds: Long = STEP_SECONDS, met: (Sight) -> Boolean): Sight = await(what, seconds, ::client, met, actual)

    /**
     * Checks that each game still runs.
     *
     * @throws CheckFailure if one ended, with its exit code and its crash report
     */
    fun requireRunning() {
        val (name, _) = running.entries.firstOrNull { !it.value.isAlive } ?: return
        val report = newestCrashReport(folder(name)) ?: File(folder(name), CONSOLE_LOG)
        throw CheckFailure("The $name ended with exit code ${running.getValue(name).exitCode}. See $report.")
    }

    /**
     * Gets what the player sees.
     *
     * @return the state of the client
     */
    fun client(): Sight = Sight(robot("state"))

    /**
     * Gets what the server knows of the player.
     *
     * @return the state on the server
     */
    fun server(): Sight = Sight(command("state $PLAYER"))

    /**
     * Lets the robot do something in the client.
     *
     * @param action the action
     * @param details the names and values of the request: texts, numbers and booleans
     * @return the answer
     */
    fun robot(action: String, vararg details: Pair<String, Any>): JsonObject {
        val request = JsonObject()
        request.addProperty("do", action)
        for ((name, value) in details) {
            when (value) {
                is Number -> request.addProperty(name, value)
                else -> request.addProperty(name, value.toString())
            }
        }

        return robot.ask(request)
    }

    /**
     * Runs a command in the console of the server.
     *
     * @param command the command
     * @return what the server answers
     */
    fun console(command: String): String = console.run(command)

    /**
     * Runs a sub-command of the robot addon on the server.
     *
     * @param command the sub-command
     * @return the answer
     */
    fun command(command: String): JsonObject = readAnswer(console.run("robot $command"))

    /**
     * Clicks something on the open screen as soon as the screen shows it, and waits for the answer of the server. For a
     * moment after a click, a screen can show less: an item is on the cursor until the server answers.
     *
     * @param thing the kind of the thing, as the readers of the robot addon name it
     * @param of the name that tells which one
     * @param times the number of clicks, without a wait between them
     */
    fun click(thing: String, of: String, times: Int = 1) {
        awaitShown(thing, of)
        robot("click", "thing" to thing, "of" to of, "times" to times)
        settle()
    }

    /**
     * Waits until the open screen shows something.
     *
     * @param thing the kind of the thing
     * @param of the name that tells which one
     */
    fun awaitShown(thing: String, of: String) {
        await("the $thing $of", STEP_SECONDS, { robot("shows", "thing" to thing, "of" to of)["shown"].asBoolean }, { it }, { "The screen '${client().screen}' does not show it" })
    }

    /**
     * Turns the player until the crosshair is on a block.
     *
     * @param block the position of the block, as the robot addon gives it
     */
    fun lookAt(block: JsonObject) {
        robot("look at block", "x" to block["x"].asInt, "y" to block["y"].asInt, "z" to block["z"].asInt)
    }

    /**
     * Waits until the server handled everything that the client sent, and the client has every answer.
     *
     * @param millis the shortest time of the wait, only for a rule of the game that counts time
     */
    fun settle(millis: Long = 0) {
        robot("settle", "millis" to millis)
    }

    /**
     * Stops the games, the client first.
     */
    fun stop() {
        while (running.isNotEmpty()) {
            running.remove(running.keys.last())?.stop()
        }
    }

    /**
     * Gets the game folder of a process.
     *
     * @param name the name of the process
     * @return the folder
     */
    private fun folder(name: String): File = File(plan.folder, name)

    companion object {

        /** The name of the player in the client. */
        const val PLAYER = "Robot"

        /** The longest wait of a step, in seconds. */
        const val STEP_SECONDS = 30L

        /** The longest wait for each part of the start of a game, in seconds. */
        const val START_SECONDS = 600L

        /** How often the client starts at most, if each join fails because of a known error of the mod. */
        const val JOIN_TRIES = 3

        /** The commands after which nothing in the world happens by itself. */
        val QUIET_WORLD = listOf("gamerule doMobSpawning false", "gamerule doDaylightCycle false", "gamerule doWeatherCycle false")

        private const val SERVER = "server"
        private const val CLIENT = "client"
        private const val PORT_PROPERTY = "atlantis.robot.port"
        private const val ROBOT_PORT = 25585
        private const val WIDTH = "1280"
        private const val HEIGHT = "720"
        private const val POLL_MILLIS = 50L
    }
}
