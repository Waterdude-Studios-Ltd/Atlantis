package games

import de.waterdu.atlantis.addon.gradle.RconClient
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Takes the lines about the game processes of a check.
 */
interface GameLog {

    /**
     * Logs what happened.
     *
     * @param text the text
     */
    fun info(text: String)

    /**
     * Logs what went wrong.
     *
     * @param text the text
     */
    fun warn(text: String)
}

/**
 * A game process that a check started.
 */
interface RunningProcess {

    /** `true` while the process runs. */
    val isAlive: Boolean

    /** The exit code, or `null` while the process runs. */
    val exitCode: Int?

    /**
     * Stops the process and waits for its end: a server gets the RCON command `stop` and is destroyed if it does not
     * end in 30 s, a client is destroyed. It does nothing if the process ended already.
     */
    fun stop()

    /**
     * Destroys the process and its child processes at once.
     */
    fun kill()

    /**
     * Asks the process to write a thread dump to its output and returns at once. It does nothing if the process ended
     * already.
     *
     * @throws IOException if the process could not be asked
     */
    fun dumpThreads()
}

/**
 * Starts the game processes of a cell.
 */
fun interface ProcessStarter {

    /**
     * Starts a process in its game folder.
     *
     * @param name `server` or `client`
     * @param spec the launch settings
     * @param dir the game folder, which is also the working folder of the process
     * @return the running process
     */
    fun start(name: String, spec: LaunchSpec, dir: File): RunningProcess
}

/**
 * Starts game processes with the launch settings: the working folder is the game folder, the output of the process
 * goes to [CONSOLE_LOG] in that folder, and its input stays open until the process stops, because the
 * NeoForge dev server stops soon after its input closes.
 *
 * @property log gets the lines about the process
 */
class GameProcessStarter(private val log: GameLog) : ProcessStarter {

    /**
     * Starts a process.
     *
     * @param name `server` or `client`
     * @param spec the launch settings
     * @param dir the game folder
     * @return the running process
     */
    override fun start(name: String, spec: LaunchSpec, dir: File): RunningProcess {
        dir.mkdirs()
        val process = ProcessBuilder(spec.command())
            .directory(dir)
            .redirectErrorStream(true)
            .redirectOutput(File(dir, CONSOLE_LOG))
            .redirectInput(ProcessBuilder.Redirect.PIPE)
            .start()
        log.info("the $name started with PID ${process.pid()} in $dir.")

        return GameProcess(name, process, dir, log)
    }
}

/**
 * A game process that [GameProcessStarter] started. A shutdown hook kills it if the JVM of the build ends first.
 *
 * @property name `server` or `client`
 * @property process the process
 * @property dir the game folder
 * @property log gets the lines about the process
 */
class GameProcess(
    private val name: String,
    private val process: Process,
    private val dir: File,
    private val log: GameLog,
) : RunningProcess {

    private val input: OutputStream = process.outputStream
    private val hook = Thread { killTree() }

    init {
        Runtime.getRuntime().addShutdownHook(hook)
    }

    /** `true` while the process runs. */
    override val isAlive: Boolean
        get() = process.isAlive

    /** The exit code, or `null` while the process runs. */
    override val exitCode: Int?
        get() = if (process.isAlive) null else process.exitValue()

    /**
     * Stops the process. A server with RCON gets `stop` and has [SERVER_STOP_SECONDS] to end. Then the process gets
     * the signal to end, and after [DESTROY_SECONDS] it is killed. The log gets the exit code.
     */
    override fun stop() {
        if (process.isAlive) {
            val rcon = File(dir, "server.properties").takeIf { it.isFile }?.let { readRcon(it) }
            if (rcon != null && sendStop(rcon.first, rcon.second)) {
                process.waitFor(SERVER_STOP_SECONDS, TimeUnit.SECONDS)
            }

            if (process.isAlive) {
                process.descendants().forEach { it.destroy() }
                process.destroy()
                process.waitFor(DESTROY_SECONDS, TimeUnit.SECONDS)
            }
        }

        kill()
        log.info("the $name ended with exit code ${process.exitValue()}.")
    }

    /**
     * Asks the JVM of the process for a thread dump with `SIGQUIT`, as `kill -3` does. The JVM writes the dump to its
     * output, so it is in [CONSOLE_LOG]. The process keeps running. A shell sends the signal, because each
     * shell has `kill`, but an image can lack the program.
     *
     * @throws IOException if the signal could not be sent
     */
    override fun dumpThreads() {
        if (!process.isAlive) {
            return
        }

        val kill = ProcessBuilder("sh", "-c", "kill -3 \"$1\"", "sh", process.pid().toString()).redirectErrorStream(true).start()
        val output = kill.inputStream.bufferedReader().use { it.readText() }.trim()
        val exitCode = kill.waitFor()
        if (exitCode != 0) {
            throw IOException("kill -3 for the $name ended with exit code $exitCode: $output")
        }

        log.info("asked the $name for a thread dump, see ${CONSOLE_LOG} in $dir.")
    }

    /**
     * Kills the process and its child processes, waits for the end and closes the input. The shutdown hook stays if
     * the process still runs.
     *
     * @throws IllegalStateException if the process still runs [DESTROY_SECONDS] after the kill
     */
    override fun kill() {
        killTree()
        check(!process.isAlive) { "The $name still runs $DESTROY_SECONDS s after the kill" }
        removeHook()
    }

    /**
     * Kills the process and its child processes if they run, and closes the input of the process.
     */
    private fun killTree() {
        process.descendants().forEach { it.destroyForcibly() }
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(DESTROY_SECONDS, TimeUnit.SECONDS)
        }

        try {
            input.close()
        } catch (_: IOException) {
        }
    }

    /**
     * Removes the shutdown hook, unless the JVM shuts down already.
     */
    private fun removeHook() {
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (_: IllegalStateException) {
        }
    }

    /**
     * Reads the RCON port and password of a server.
     *
     * @param file the `server.properties` of the server
     * @return the port and password, or `null` if RCON is off
     */
    private fun readRcon(file: File): Pair<Int, String>? {
        val properties = Properties().apply { file.reader().use { load(it) } }
        if (properties.getProperty("enable-rcon") != "true") {
            return null
        }

        val port = properties.getProperty("rcon.port")?.toIntOrNull() ?: return null
        val password = properties.getProperty("rcon.password") ?: return null
        return port to password
    }

    /**
     * Sends `stop` over RCON.
     *
     * @param port the RCON port
     * @param password the RCON password
     * @return `true` if the command was sent; the server can close the connection before it answers
     */
    private fun sendStop(port: Int, password: String): Boolean = try {
        RconClient("127.0.0.1", port, RCON_TIMEOUT_MILLIS).use { client ->
            client.login(password)
            try {
                client.command("stop")
            } catch (_: IOException) {
            }

            true
        }
    } catch (e: IOException) {
        log.warn("RCON stop of the $name failed (${e.message}). The process gets a signal to end.")
        false
    }

    companion object {

        /** The time that a server has to end after `stop`. */
        const val SERVER_STOP_SECONDS = 30L

        /** The time that a process has to end after the signal to end, and after a kill. */
        const val DESTROY_SECONDS = 15L

        private const val RCON_TIMEOUT_MILLIS = 5_000
    }
}
