package joincheck

import java.io.File
import java.io.IOException
import java.security.SecureRandom

/**
 * A game process that the runner started.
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
 * The result of one cell.
 *
 * @property cell the name of the cell
 * @property passed whether the cell passed
 * @property summary the line for the summary: `PASS` or `FAIL`, the cell, its time and, for a failure, why
 */
data class CellResult(val cell: String, val passed: Boolean, val summary: String)

/**
 * Runs the cells of the join check, one at a time. For each cell it writes fresh game folders, starts the server and
 * waits for its start, starts the client, and reads the verdict files until each passes, one fails, a process exits,
 * or the timeout. A crash cell ([JoinCell.crash]) runs twice in the same game folders: when the server verdict of the
 * first run passed, the runner kills each process and starts it again. After a timeout, each process first writes a thread
 * dump to its log. The runner always stops every process that it started.
 *
 * @property processes starts the processes
 * @property clock gives the current time in milliseconds
 * @property timeoutMillis the time that a cell may take, from the start of its first process. Each of the two runs of a
 *     crash cell has this time.
 * @property sleep waits for a number of milliseconds
 */
class JoinCheckRunner(
    val processes: ProcessStarter,
    val clock: () -> Long,
    val timeoutMillis: Long,
    val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    /**
     * Runs one cell. The cell folder is deleted first, so no file of an earlier run is read. The client of a
     * single-player cell gets [SINGLE_SETTINGS], a broken addon jar and a saved world that must not open.
     *
     * @param cell the cell
     * @param dir the cell folder, which gets one game folder per process
     * @param launches the launch settings by process name: `server`, `client`, or both
     * @return the result of the cell
     * @throws IOException if the cell folder cannot be deleted
     * @throws InterruptedException if the thread is interrupted while the cell runs or while its processes stop; each
     *     process is then killed, and after an interrupt during the stop the interrupt flag is set again
     */
    fun run(cell: JoinCell, dir: File, launches: Map<String, LaunchSpec>): CellResult {
        if (!dir.deleteRecursively()) {
            throw IOException("Cannot delete the cell folder $dir")
        }

        dir.mkdirs()
        launches.keys.forEach { File(dir, it).mkdirs() }
        launches["server"]?.let { writeServerFiles(File(dir, "server")) }
        launches["client"]?.let { File(dir, "client/options.txt").writeText(VanillaFiles.GAME_OPTIONS) }

        if (cell.server == Side.SINGLE) {
            File(dir, "client/$SETTINGS_FILE").apply { parentFile.mkdirs() }.writeText(SINGLE_SETTINGS)
            File(dir, "client/$BROKEN_ADDON").apply { parentFile.mkdirs() }.writeText("This is no addon.\n")
            File(dir, "client/saves/refused/level.dat").apply { parentFile.mkdirs() }.writeText("This is no world.\n")
        }

        val run = CellRun(cell, dir, launches.keys)
        var ended = false
        var stop = Stop(emptyList(), false)
        val outcome = try {
            run.execute(launches).also { ended = true }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            ended = true
            run.outcome(false, "the check failed with ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            stop = run.stopAll(!ended)
        }

        if (stop.interrupted) {
            Thread.currentThread().interrupt()
            throw InterruptedException("The stop of the processes of ${cell.name} was interrupted")
        }

        return format(cell, outcome, stop.failures)
    }

    /**
     * Builds the result line of a cell. A process that could not be stopped fails the cell, and the line names it
     * after the outcome.
     *
     * @param cell the cell
     * @param outcome the outcome of the checks
     * @param stopFailures a description of each process that could not be stopped
     * @return the result
     */
    private fun format(cell: JoinCell, outcome: Outcome, stopFailures: List<String>): CellResult {
        if (outcome.passed && stopFailures.isEmpty()) {
            return CellResult(cell.name, true, "PASS ${cell.name} in ${outcome.seconds} s.")
        }

        val reasons = listOfNotNull(outcome.reason?.trim()?.removeSuffix(".")?.takeIf { it.isNotEmpty() }) + stopFailures
        val text = if (outcome.passed) "each verdict passed, but ${reasons.joinToString("; ")}" else reasons.joinToString("; ")
        val end = if (text.endsWith('.') || text.endsWith('!') || text.endsWith('?')) "" else "."
        return CellResult(cell.name, false, "FAIL ${cell.name} after ${outcome.seconds} s: $text$end")
    }

    /**
     * Writes `server.properties` and `eula.txt` into the game folder of a server.
     *
     * @param dir the game folder
     */
    private fun writeServerFiles(dir: File) {
        val password = ByteArray(PASSWORD_BYTES).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        File(dir, "server.properties").writeText(
            """
            online-mode=false
            server-port=$SERVER_PORT
            enable-rcon=true
            rcon.port=$RCON_PORT
            rcon.password=$password
            """.trimIndent() + "\n"
        )
        File(dir, "eula.txt").writeText("eula=true\n")
    }

    /**
     * The state of one run of a cell.
     *
     * @property cell the cell
     * @property dir the cell folder
     * @property names the names of the processes of the cell
     */
    private inner class CellRun(val cell: JoinCell, val dir: File, val names: Set<String>) {

        private val started = mutableListOf<Pair<String, RunningProcess>>()
        private var startMillis: Long? = null
        private var runMillis: Long? = null

        /**
         * Starts the processes and waits for the result. In a crash cell, the second run gets [RESTARTED_PROPERTY], and its
         * verdicts are the result.
         *
         * @param launches the launch settings by process name
         * @return the outcome
         */
        fun execute(launches: Map<String, LaunchSpec>): Outcome {
            startAll(launches)?.let { return it }
            if (!cell.crash) {
                return awaitVerdicts(cell.expectedVerdicts)
            }

            val beforeCrash = awaitVerdicts(setOf("server"))
            if (!beforeCrash.passed) {
                return beforeCrash.copy(reason = "before the crash: ${beforeCrash.reason}")
            }

            crash()
            startAll(launches.mapValues { it.value.withSystemProperties(mapOf(RESTARTED_PROPERTY to "true")) })?.let { return it }

            return awaitVerdicts(cell.expectedVerdicts)
        }

        /**
         * Starts the server, waits for its start, and starts the client. The timeout counts from here.
         *
         * @param launches the launch settings by process name
         * @return a failed outcome, or `null` when each process runs
         */
        private fun startAll(launches: Map<String, LaunchSpec>): Outcome? {
            runMillis = clock()
            launches["server"]?.let { spec ->
                start("server", spec)
                awaitServerStart()?.let { return it }
            }
            launches["client"]?.let { start("client", it) }

            return null
        }

        /**
         * Kills the processes, the server first, so that it saves nothing more. Then sets aside the verdicts and logs of
         * the first run, because the second run is read from the same files. The world and the settings stay.
         *
         * @throws IOException if a file cannot be set aside
         */
        private fun crash() {
            while (started.isNotEmpty()) {
                started.first().second.kill()
                started.removeAt(0)
            }

            for (name in names) {
                val before = File(dir, "$name/$BEFORE_CRASH").apply { mkdirs() }
                for (path in listOf(VERDICT_FOLDER, CONSOLE_LOG, LOG_FOLDER)) {
                    val file = File(dir, "$name/$path")
                    if (file.exists() && !file.renameTo(File(before, path))) {
                        throw IOException("Cannot move $file to $before")
                    }
                }
            }
        }

        /**
         * Builds an outcome with the time from the start of the first process.
         *
         * @param passed whether the checks passed
         * @param reason why the checks failed, or `null` for a pass
         * @return the outcome
         */
        fun outcome(passed: Boolean, reason: String?): Outcome =
            Outcome(passed, reason, (clock() - (startMillis ?: clock())) / 1000)

        /**
         * Builds the outcome of a timeout, and lets each process that still runs write a thread dump to its log, so that
         * the log shows where it hangs. A dump that fails changes nothing but the reason.
         *
         * @param reason what the check waited for
         * @return the failed outcome, with the time before the dumps
         */
        private fun timeout(reason: String): Outcome {
            val outcome = outcome(false, "timed out: $reason")
            val failures = started.filter { it.second.isAlive }.mapNotNull { (name, process) ->
                try {
                    process.dumpThreads()
                    null
                } catch (e: IOException) {
                    "the $name wrote no thread dump (${errorText(e)})"
                }
            }
            sleep(DUMP_MILLIS)

            return outcome.copy(reason = (listOfNotNull(outcome.reason) + failures).joinToString("; "))
        }

        /**
         * Stops every started process, the last started first. A process whose stop fails is killed. A failure of one
         * process never keeps the others from being stopped. After an interrupt, each remaining process is killed at
         * once, and the result tells the caller to end the run.
         *
         * @param fast `true` to kill each process at once, such as when the build was cancelled
         * @return each process that could not be stopped or killed, and whether an interrupt came during the stop
         */
        fun stopAll(fast: Boolean): Stop {
            val failures = mutableListOf<String>()
            var kill = fast
            var interrupted = false
            for ((name, process) in started.reversed()) {
                val stopError = try {
                    if (kill) {
                        process.kill()
                    } else {
                        process.stop()
                    }
                    null
                } catch (e: InterruptedException) {
                    interrupted = true
                    kill = true
                    e
                } catch (e: Exception) {
                    e
                }
                if (stopError == null) {
                    continue
                }

                try {
                    process.kill()
                } catch (e: InterruptedException) {
                    interrupted = true
                    kill = true
                    failures += "the $name could not be stopped (${errorText(stopError)}) or killed (${errorText(e)})"
                } catch (e: Exception) {
                    failures += "the $name could not be stopped (${errorText(stopError)}) or killed (${errorText(e)})"
                }
            }

            return Stop(failures, interrupted)
        }

        /**
         * Starts a process in its game folder.
         *
         * @param name the name of the process
         * @param spec the launch settings
         */
        private fun start(name: String, spec: LaunchSpec) {
            if (startMillis == null) {
                startMillis = clock()
            }

            started += name to processes.start(name, spec, File(dir, name))
        }

        /**
         * Waits for the start line of the server.
         *
         * @return a failed outcome, or `null` when the server finished its start
         */
        private fun awaitServerStart(): Outcome? {
            val server = File(dir, "server")
            while (true) {
                if (START_LOGS.any { File(server, it).let { log -> log.isFile && START_LINE in log.readText() } }) {
                    return null
                }

                exited("before it finished its start")?.let { return outcome(false, it) }
                if (timedOut()) {
                    return timeout("the server did not finish its start")
                }

                sleep(POLL_MILLIS)
            }
        }

        /**
         * Reads the verdict files until each passes, one fails, a process exits or the timeout. After the first
         * failure it waits up to [SETTLE_MILLIS] for the other verdicts to end, so that the summary names each failed
         * step. When a process exits and a verdict failed, the failed steps come first and the exit after them.
         *
         * @param sides the sides whose verdicts count
         * @return the outcome
         */
        private fun awaitVerdicts(sides: Set<String>): Outcome {
            var failedAt: Long? = null
            while (true) {
                val verdicts = readVerdicts(sides)
                if (verdicts.values.all { it?.state == State.PASS }) {
                    return outcome(true, null)
                }

                val ended = verdicts.values.all { it != null && it.state != State.RUNNING }
                if (verdicts.values.any { it?.state == State.FAIL }) {
                    failedAt = failedAt ?: clock()
                    if (ended || clock() - failedAt >= SETTLE_MILLIS || timedOut()) {
                        return outcome(false, describe(verdicts))
                    }
                }

                exited("before the cell ended")?.let { exit ->
                    val latest = readVerdicts(sides)
                    val failed = latest.values.any { it?.state == State.FAIL }
                    return outcome(false, if (failed) "${describe(latest)}; $exit" else exit)
                }

                if (failedAt == null && timedOut()) {
                    return timeout(describe(verdicts))
                }

                sleep(POLL_MILLIS)
            }
        }

        /**
         * Reads verdict files. A verdict is in the game folder of the process with the name of its side,
         * or else in the folder of the one process of the cell.
         *
         * @param sides the sides whose verdicts count
         * @return the verdict of each side, or `null` for a side without a readable file
         */
        private fun readVerdicts(sides: Set<String>): Map<String, Verdict?> = sides.associateWith { side ->
            val folder = if (side in names) side else names.single()
            readVerdict(File(dir, "$folder/$VERDICT_FOLDER/$side.json"))
        }

        /**
         * Describes the verdicts for a failure: each failed step, the step that each running side waits for, and each
         * side without a verdict.
         *
         * @param verdicts the verdict of each expected side
         * @return the description
         */
        private fun describe(verdicts: Map<String, Verdict?>): String = verdicts.map { (side, verdict) ->
            when (verdict?.state) {
                null -> "the $side wrote no verdict"
                State.PASS -> "the $side passed"
                State.RUNNING -> "the $side waits for ${verdict.waiting ?: "nothing"}"
                State.FAIL -> verdict.steps.firstOrNull { !it.pass }?.let { step ->
                    "the $side step ${step.name} failed" + if (step.detail.isBlank()) "" else ": ${step.detail.trim()}"
                } ?: "the $side verdict failed without a failed step"
            }
        }.joinToString("; ")

        /**
         * Finds a started process that ended.
         *
         * @param phase when the process ended, such as `before the cell ended`
         * @return a description with the exit code and the newest crash report, or `null` if each process runs
         */
        private fun exited(phase: String): String? {
            val (name, process) = started.firstOrNull { !it.second.isAlive } ?: return null
            val report = newestCrashReport(File(dir, name))?.let { "crash report: ${it.path}" } ?: "no crash report"

            return "the $name exited with exit code ${process.exitCode} $phase ($report)"
        }

        /**
         * Checks the time of the current run of the cell against the timeout.
         *
         * @return `true` if the run took longer than the timeout
         */
        private fun timedOut(): Boolean = clock() - (runMillis ?: clock()) >= timeoutMillis
    }

    /**
     * The outcome of the checks of a cell, before its processes are stopped.
     *
     * @property passed whether every expected verdict passed
     * @property reason why the checks failed, or `null` for a pass
     * @property seconds the time from the start of the first process
     */
    private data class Outcome(val passed: Boolean, val reason: String?, val seconds: Long)

    /**
     * The result of the stop of the processes of a cell.
     *
     * @property failures a description of each process that could not be stopped or killed
     * @property interrupted whether an interrupt came during the stop
     */
    private data class Stop(val failures: List<String>, val interrupted: Boolean)

    companion object {

        /** The port of the server. */
        const val SERVER_PORT = 25565

        /** The RCON port of the server. */
        const val RCON_PORT = 25575

        /** The file in each game folder that gets the output of the process. */
        const val CONSOLE_LOG = "console.log"

        /** The folder in each game folder that gets the logs and verdicts of a crash cell from before the crash. */
        const val BEFORE_CRASH = "before-crash"

        /** The system property that tells the check addon that this is the second run of a crash cell. */
        const val RESTARTED_PROPERTY = "atlantis.joincheck.restarted"

        /** The time between two reads of the verdict files. */
        const val POLL_MILLIS = 500L

        /** The longest wait for the other verdicts after the first failure. */
        const val SETTLE_MILLIS = 10_000L

        /** The time that the processes get to write their thread dumps after a timeout. */
        const val DUMP_MILLIS = 5_000L

        /**
         * The Atlantis settings of the client of a single-player cell. They turn on the static Atlantis level
         * `atlantis:example`, so that the world that the check creates has a level stem that vanilla does not know, and
         * the experimental settings warning would keep the world closed.
         */
        const val SINGLE_SETTINGS = "create_default_atlantis_level: true\n"

        /** An addon that Trident skips, so that the client can check that no world opens. */
        private const val BROKEN_ADDON = "config/atlantis/trident/broken.jar"

        private const val SETTINGS_FILE = "config/atlantis/atlantis.aon"

        private const val PASSWORD_BYTES = 16
        private const val VERDICT_FOLDER = "joincheck"
        private const val LOG_FOLDER = "logs"
        private const val START_LINE = "Done ("
        private val START_LOGS = listOf(CONSOLE_LOG, "$LOG_FOLDER/latest.log")

        /**
         * Describes an exception by its class and message.
         *
         * @param error the exception
         * @return the description
         */
        private fun errorText(error: Exception): String = "${error.javaClass.simpleName}: ${error.message}"

        /**
         * Finds the newest crash report of a game folder: a file in `crash-reports/` or a JVM `hs_err_pid*.log`.
         *
         * @param dir the game folder
         * @return the newest report, or `null` if there is none
         */
        fun newestCrashReport(dir: File): File? {
            val reports = File(dir, "crash-reports").listFiles()?.filter { it.isFile }.orEmpty()
            val jvmReports = dir.listFiles { file -> file.name.startsWith("hs_err_pid") }?.toList().orEmpty()

            return (reports + jvmReports).maxByOrNull { it.lastModified() }
        }
    }
}
