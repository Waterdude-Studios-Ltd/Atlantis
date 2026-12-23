package joincheck

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.logging.Logger
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.ClosedByInterruptException
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Runs the join check cells: real clients join real servers, and the check addon on each Atlantis process writes a
 * verdict. Each Atlantis process starts from the launch settings of its loader's run task, with the check's system
 * properties and arguments added, in its own game folder under `build/join-checks/<cell>/`. A vanilla server is
 * Mojang's server jar, a vanilla client is Mojang's client from [VanillaFiles], and a single-player cell runs only the
 * client, which opens a world of its own. The task writes `build/join-checks/summary.txt` with one line per cell and
 * fails if a cell failed.
 */
abstract class JoinCheck : DefaultTask() {

    /** The names of the cells, separated by commas; empty for all cells. */
    @get:Input
    abstract val cells: Property<String>

    /**
     * The time in seconds that a cell may take from the start of its first process, before the hold time. Each of the two
     * runs of a crash cell has this time.
     */
    @get:Input
    abstract val timeoutSeconds: Property<Long>

    /** The time in seconds that a peer must stay connected, which is added to the timeout. */
    @get:Input
    abstract val holdSeconds: Property<Int>

    /** The folder of the results, `build/join-checks`. It is deleted when the task starts. */
    @get:Internal
    abstract val outputDirectory: DirectoryProperty

    /** The class and resource folders of the check addon, loaded as the dev addon. */
    @get:Internal
    abstract val fixture: ConfigurableFileCollection

    /** The cache folder of the vanilla server and client files, below the Gradle user home by default. */
    @get:Internal
    abstract val vanillaCache: DirectoryProperty

    /** The assets folder whose objects the vanilla client copies instead of downloads: Loom's, by default. */
    @get:Internal
    abstract val reuseAssets: DirectoryProperty

    private val loaders = mutableMapOf<Side, LoaderRuns>()

    init {
        cells.convention("")
        timeoutSeconds.convention(DEFAULT_TIMEOUT_SECONDS)
        holdSeconds.convention(DEFAULT_HOLD_SECONDS)
        val gradleHome = project.gradle.gradleUserHomeDir
        vanillaCache.convention(project.layout.dir(project.provider { File(gradleHome, "caches/atlantis-joincheck/vanilla-${VanillaFiles.VERSION}") }))
        reuseAssets.convention(project.layout.dir(project.provider { File(gradleHome, "caches/fabric-loom/assets") }))
        dependsOn(fixture)
        dependsOn(cells.map { runDependencies(JoinCell.parse(it)) })
    }

    /**
     * Adds the run tasks of a loader.
     *
     * @param side the loader
     * @param client the client run task
     * @param server the server run task
     */
    fun loader(side: Side, client: TaskProvider<JavaExec>, server: TaskProvider<JavaExec>) {
        loaders[side] = LoaderRuns(client, server)
    }

    /**
     * Gives what the run tasks of the chosen cells depend on, also through their input files, but not the run tasks
     * themselves.
     *
     * @param chosen the chosen cells
     * @return the dependencies
     */
    private fun runDependencies(chosen: List<JoinCell>): List<Any> {
        val tasks = loaders.flatMap { (side, runs) ->
            listOfNotNull(
                runs.client.takeIf { chosen.any { it.client == side } },
                runs.server.takeIf { chosen.any { it.server == side } },
            )
        }

        return tasks.map { it.get() }.flatMap { listOf(it.taskDependencies, it.inputs.files) }
    }

    /**
     * Runs the chosen cells one after the other, writes the summary and fails if a cell failed.
     */
    @TaskAction
    fun check() {
        requireHeadless(System.getenv(HEADLESS_VARIABLE))
        val chosen = JoinCell.parse(cells.get())
        val unsupported = chosen.filter { (it.client != Side.VANILLA && it.client !in loaders) || (it.server in loaderSides && it.server !in loaders) }
        if (unsupported.isNotEmpty()) {
            throw GradleException("joinCheck has no run tasks for the cells ${unsupported.joinToString(", ") { it.name }}.")
        }

        val output = outputDirectory.get().asFile
        if (!output.deleteRecursively()) {
            throw GradleException("Cannot delete $output, which holds the results of an earlier run.")
        }

        output.mkdirs()

        val specs = mutableMapOf<TaskProvider<JavaExec>, LaunchSpec>()
        val read = { task: TaskProvider<JavaExec> -> specs.getOrPut(task) { task.get().launchSpec() } }
        val timeoutMillis = (timeoutSeconds.get() + holdSeconds.get()) * 1000L
        val runner = JoinCheckRunner(GameProcessStarter(logger), System::currentTimeMillis, timeoutMillis)

        val summary = File(output, "summary.txt")
        val results = mutableListOf<CellResult>()
        for (cell in chosen) {
            logger.lifecycle("Join check: the cell ${cell.name} starts.")
            val dir = File(output, cell.name)
            val result = runGuarded(cell) { runner.run(cell, dir, launches(cell, dir, read)) }
            logger.lifecycle(result.summary)
            results += result
            summary.writeText(results.joinToString("\n", postfix = "\n") { it.summary })
        }

        logger.lifecycle("Join check summary:\n" + summary.readText().trimEnd())

        val failed = results.count { !it.passed }
        if (failed > 0) {
            val cellsText = if (failed == 1) "cell" else "cells"
            throw GradleException("$failed of ${results.size} join check $cellsText failed. See ${summary.path}.")
        }
    }

    /**
     * Gives the launch settings of the processes of a cell. A single-player cell has only a client. A vanilla side
     * gets Mojang's files and no check settings.
     *
     * @param cell the cell
     * @param dir the cell folder
     * @param read reads the launch settings of a run task
     * @return the settings by process name, the server first
     */
    private fun launches(cell: JoinCell, dir: File, read: (TaskProvider<JavaExec>) -> LaunchSpec): Map<String, LaunchSpec> {
        val client = if (cell.client == Side.VANILLA) {
            vanillaClientSpec(File(dir, "client"))
        } else {
            atlantisClientSpec(cell, read(loaders.getValue(cell.client).client))
        }
        if (cell.server == Side.SINGLE) {
            return linkedMapOf("client" to client)
        }

        val server = if (cell.server == Side.VANILLA) {
            vanillaServerSpec()
        } else {
            serverSpec(cell, read(loaders.getValue(cell.server).server))
        }
        return linkedMapOf("server" to server, "client" to client)
    }

    /**
     * Gives the launch settings of the vanilla server: `java -jar <server jar> nogui`, with the Java of the build.
     *
     * @return the settings, with `-jar` in place of the main class
     */
    private fun vanillaServerSpec(): LaunchSpec {
        val jar = VanillaFiles.serverJar(vanillaCache.get().asFile)
        val java = File(System.getProperty("java.home"), "bin/java").path

        return LaunchSpec(java, "-jar", emptyList(), emptyList(), listOf(jar.absolutePath, NOGUI))
    }

    /**
     * Gives the launch settings of the vanilla client for the architecture of the build JVM, with quick play to the
     * server of the cell.
     *
     * @param gameDir the game folder of the client
     * @return the settings
     */
    private fun vanillaClientSpec(gameDir: File): LaunchSpec {
        val reuse = reuseAssets.get().asFile.takeIf { it.isDirectory }
        val spec = VanillaFiles.clientLaunch(vanillaCache.get().asFile, gameDir, System.getProperty("os.arch"), reuse)

        return spec.withArgs(*quickPlay())
    }

    /**
     * Gives the launch settings of a client with Atlantis: the check's system properties and, unless the cell is a
     * single-player cell, quick play to the server of the cell. In single player the check addon opens the world. The
     * client of a cell that runs twice gets a fixed name, because a dev client has a random one, and the second run must
     * have the same player.
     *
     * @param cell the cell
     * @param spec the launch settings of the client run task
     * @return the settings of the client process
     */
    private fun atlantisClientSpec(cell: JoinCell, spec: LaunchSpec): LaunchSpec {
        val withProperties = spec.withSystemProperties(checkProperties(cell))
        val named = if (cell.crash) withProperties.withUsername(CRASH_PLAYER) else withProperties
        if (cell.server == Side.SINGLE) {
            return named
        }
        return named.withArgs(*quickPlay())
    }

    /**
     * Gives the quick play arguments that join the server of a cell.
     *
     * @return the arguments
     */
    private fun quickPlay(): Array<String> = arrayOf("--quickPlayMultiplayer", "localhost:${JoinCheckRunner.SERVER_PORT}")

    /**
     * Adds the check's settings to the launch settings of a server: the system properties and, if the run task does
     * not pass it already, `nogui`.
     *
     * @param cell the cell
     * @param spec the launch settings of the server run task
     * @return the settings of the server process
     */
    private fun serverSpec(cell: JoinCell, spec: LaunchSpec): LaunchSpec {
        val withProperties = spec.withSystemProperties(checkProperties(cell))
        if (NOGUI in spec.args) {
            return withProperties
        }
        return withProperties.withArgs(NOGUI)
    }

    /**
     * Gives the system properties of the check addon for a process of a cell.
     *
     * @param cell the cell
     * @return the properties
     */
    private fun checkProperties(cell: JoinCell): Map<String, String> = linkedMapOf(
        "atlantis.trident.dev" to fixture.files.joinToString(File.pathSeparator) { it.absolutePath },
        "atlantis.trident.watch" to "false",
        "atlantis.joincheck.cell" to cell.name,
        "atlantis.joincheck.hold" to holdSeconds.get().toString(),
    )

    /**
     * The run tasks of one loader.
     *
     * @property client the client run task
     * @property server the server run task
     */
    private data class LoaderRuns(val client: TaskProvider<JavaExec>, val server: TaskProvider<JavaExec>)

    companion object {

        /** The default timeout of a cell in seconds, three times the slowest join that spike 2 measured. */
        const val DEFAULT_TIMEOUT_SECONDS = 900L

        /** The default hold time in seconds, the same as the check addon's default. */
        const val DEFAULT_HOLD_SECONDS = 10

        /** The environment variable that the image's entry point sets to `1`. */
        const val HEADLESS_VARIABLE = "ATLANTIS_HEADLESS"

        private const val NOGUI = "nogui"
        private const val CRASH_PLAYER = "JoinCheck"

        private val loaderSides = setOf(Side.NEOFORGE, Side.FABRIC)

        /**
         * Refuses to run outside the headless image, where the task would fill the Gradle home of the host with game
         * files and start games on its desktop.
         *
         * @param value the value of [HEADLESS_VARIABLE], or `null` if it is not set
         * @throws GradleException if the value is not `1`
         */
        fun requireHeadless(value: String?) {
            if (value != "1") {
                throw GradleException(
                    "joinCheck runs only in the headless container. Run it with scripts/headless, for example " +
                        "scripts/headless joinCheck -Pcells=fabric-fabric. CI does this itself.",
                )
            }
        }

        /**
         * Runs a cell and turns an error that belongs to the cell into a failed result. An interrupt or a cancel ends
         * the run: the error is thrown again.
         *
         * @param cell the cell
         * @param block runs the cell
         * @return the result of the cell
         * @throws InterruptedException if the thread was interrupted
         * @throws ClosedByInterruptException if an interrupt closed a channel, as in a download
         */
        fun runGuarded(cell: JoinCell, block: () -> CellResult): CellResult = try {
            block()
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            if (Thread.currentThread().isInterrupted || e is ClosedByInterruptException) {
                throw e
            }

            CellResult(cell.name, false, "FAIL ${cell.name} after 0 s: the cell could not start (${e.javaClass.simpleName}: ${e.message}).")
        }
    }
}

/**
 * Starts game processes with the launch settings: the working folder is the game folder, the output of the process
 * goes to [JoinCheckRunner.CONSOLE_LOG] in that folder, and its input stays open until the process stops, because the
 * NeoForge dev server stops soon after its input closes.
 *
 * @property logger the logger of the task
 */
class GameProcessStarter(private val logger: Logger) : ProcessStarter {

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
            .redirectOutput(File(dir, JoinCheckRunner.CONSOLE_LOG))
            .redirectInput(ProcessBuilder.Redirect.PIPE)
            .start()
        logger.lifecycle("Join check: the $name started with PID ${process.pid()} in $dir.")

        return GameProcess(name, process, dir, logger)
    }
}

/**
 * A game process that [GameProcessStarter] started. A shutdown hook kills it if the JVM of the build ends first.
 *
 * @property name `server` or `client`
 * @property process the process
 * @property dir the game folder
 * @property logger the logger of the task
 */
class GameProcess(
    private val name: String,
    private val process: Process,
    private val dir: File,
    private val logger: Logger,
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
        logger.lifecycle("Join check: the $name ended with exit code ${process.exitValue()}.")
    }

    /**
     * Asks the JVM of the process for a thread dump with `SIGQUIT`, as `kill -3` does. The JVM writes the dump to its
     * output, so it is in [JoinCheckRunner.CONSOLE_LOG]. The process keeps running. A shell sends the signal, because each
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

        logger.lifecycle("Join check: asked the $name for a thread dump, see ${JoinCheckRunner.CONSOLE_LOG} in $dir.")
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
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), RCON_TIMEOUT_MILLIS)
            socket.soTimeout = RCON_TIMEOUT_MILLIS
            val input = DataInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            output.write(rconPacket(1, RCON_LOGIN, password))
            output.flush()
            if (readRconId(input) != 1) {
                throw IOException("The server refused the RCON password")
            }

            output.write(rconPacket(2, RCON_COMMAND, "stop"))
            output.flush()
            try {
                readRconId(input)
            } catch (_: IOException) {
            }

            true
        }
    } catch (e: IOException) {
        logger.warn("Join check: RCON stop of the $name failed ({}). The process gets a signal to end.", e.message)
        false
    }

    companion object {

        /** The time that a server has to end after `stop`. */
        const val SERVER_STOP_SECONDS = 30L

        /** The time that a process has to end after the signal to end, and after a kill. */
        const val DESTROY_SECONDS = 15L

        private const val RCON_TIMEOUT_MILLIS = 5_000
        private const val RCON_LOGIN = 3
        private const val RCON_COMMAND = 2

        /**
         * Encodes an RCON packet with its length prefix.
         *
         * @param id the request ID
         * @param type the packet type
         * @param payload the payload
         * @return the packet
         */
        private fun rconPacket(id: Int, type: Int, payload: String): ByteArray {
            val bytes = payload.toByteArray(Charsets.UTF_8)
            return ByteBuffer.allocate(4 + 4 + 4 + bytes.size + 2).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(4 + 4 + bytes.size + 2)
                .putInt(id)
                .putInt(type)
                .put(bytes)
                .put(0)
                .put(0)
                .array()
        }

        /**
         * Reads one RCON packet and gives its request ID.
         *
         * @param input the input of the connection
         * @return the request ID, which is -1 for a refused login
         */
        private fun readRconId(input: DataInputStream): Int {
            val header = ByteArray(4).also { input.readFully(it) }
            val length = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).int
            if (length < 10 || length > 1 shl 20) {
                throw IOException("Invalid RCON packet length $length")
            }

            val body = ByteArray(length).also { input.readFully(it) }
            return ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).int
        }
    }
}

/**
 * Fills the Gradle home for the join checks: the run tasks of both loaders (through the dependencies of the task) and
 * the vanilla server jar, client files and assets. CI runs it once, so that every cell finds a complete Gradle home. Like
 * [JoinCheck], it runs only in the headless container.
 */
abstract class JoinCheckPrepare : DefaultTask() {

    /** The cache folder of the vanilla server and client files, below the Gradle user home by default. */
    @get:Internal
    abstract val vanillaCache: DirectoryProperty

    /** The assets folder whose objects the vanilla client copies instead of downloads: Loom's, by default. */
    @get:Internal
    abstract val reuseAssets: DirectoryProperty

    /** A folder for the throwaway game folder of the vanilla client. */
    @get:Internal
    abstract val scratch: DirectoryProperty

    init {
        val gradleHome = project.gradle.gradleUserHomeDir
        vanillaCache.convention(project.layout.dir(project.provider { File(gradleHome, "caches/atlantis-joincheck/vanilla-${VanillaFiles.VERSION}") }))
        reuseAssets.convention(project.layout.dir(project.provider { File(gradleHome, "caches/fabric-loom/assets") }))
    }

    /**
     * Downloads the vanilla files for the architecture of the build JVM.
     */
    @TaskAction
    fun prepare() {
        JoinCheck.requireHeadless(System.getenv(JoinCheck.HEADLESS_VARIABLE))
        val cache = vanillaCache.get().asFile
        val gameDir = scratch.get().asFile
        gameDir.deleteRecursively()
        try {
            VanillaFiles.serverJar(cache)
            VanillaFiles.clientLaunch(cache, gameDir, System.getProperty("os.arch"), reuseAssets.get().asFile.takeIf { it.isDirectory })
        } finally {
            gameDir.deleteRecursively()
        }

        logger.lifecycle("Join check: the vanilla files are in $cache.")
    }
}
