package joincheck

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the run of one cell with fake processes and a fake clock.
 */
class JoinCheckRunnerTest {

    /** The temporary folder of a test. */
    @TempDir
    lateinit var root: File

    private val cell = JoinCell.parse("fabric-fabric").single()

    private val spec = LaunchSpec("java", "Main", emptyList(), emptyList(), emptyList())

    private val launches = mapOf("server" to spec, "client" to spec)

    /** Checks that the cell passes when the server and the client verdicts pass, and that the client starts after the server. */
    @Test
    fun aCellPassesWhenEveryExpectedVerdictPasses() {
        val world = FakeWorld()
        world.onStart("server") { dir ->
            world.at(1_000) { serverDone(dir) }
            world.at(5_000) { verdict(dir, "server", "pass") }
        }
        world.onStart("client") { dir -> world.at(world.now + 3_000) { verdict(dir, "client", "pass") } }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertTrue(result.passed, result.summary)
        assertEquals("fabric-fabric", result.cell)
        assertTrue(result.summary.startsWith("PASS fabric-fabric"), result.summary)
        assertTrue(world.startTimes.getValue("client") >= 1_000, "The client started before the server was done")
        assertTrue(world.now < TIMEOUT)
    }

    /** Checks that the game folders get their files before the processes start. */
    @Test
    fun theGameFoldersAreWrittenBeforeTheProcessesStart() {
        val world = FakeWorld()
        val seen = mutableMapOf<String, List<String>>()
        world.onStart("server") { dir ->
            seen["server"] = listOf(File(dir, "server.properties").readText(), File(dir, "eula.txt").readText())
            serverDone(dir)
        }
        world.onStart("client") { dir -> seen["client"] = listOf(File(dir, "options.txt").readText()) }

        world.runner(TIMEOUT).run(cell, cellDir(), launches)

        val properties = seen.getValue("server")[0].lines()
        assertTrue("online-mode=false" in properties, properties.toString())
        assertTrue("server-port=25565" in properties, properties.toString())
        assertTrue("enable-rcon=true" in properties, properties.toString())
        assertTrue(properties.any { it.startsWith("rcon.port=") }, properties.toString())
        assertTrue(properties.any { it.startsWith("rcon.password=") && it.length > "rcon.password=".length + 8 }, properties.toString())
        assertEquals("eula=true", seen.getValue("server")[1].trim())
        assertEquals(VanillaFiles.GAME_OPTIONS, seen.getValue("client")[0])
    }

    /** Checks that a failed step fails the cell, and that the summary names the step and its detail. */
    @Test
    fun aFailedVerdictFailsTheCellWithItsStep() {
        val world = FakeWorld()
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "running", "join_done")
        }
        world.onStart("client") { dir ->
            world.at(world.now + 2_000) {
                verdict(dir, "client", "fail", steps = """{"name":"request_reply","pass":false,"millis":10,"detail":"The reply is 3"}""")
            }
        }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertFalse(result.passed)
        assertTrue(result.summary.startsWith("FAIL fabric-fabric"), result.summary)
        assertTrue("request_reply" in result.summary, result.summary)
        assertTrue("The reply is 3" in result.summary, result.summary)
        assertTrue(world.now < TIMEOUT)
    }

    /** Checks that a process that exits before its verdict fails the cell at once, with the exit code and the newest crash report. */
    @Test
    fun earlyExitFailsAtOnce() {
        val world = FakeWorld()
        world.onStart("server") { dir -> serverDone(dir) }
        world.onStart("client") { dir ->
            world.at(world.now + 2_000) {
                val reports = File(dir, "crash-reports").apply { mkdirs() }
                File(reports, "crash-old.txt").apply { writeText("old") }.setLastModified(1_000_000)
                File(reports, "crash-new.txt").apply { writeText("new") }.setLastModified(2_000_000)
                world.process("client").exit(1)
            }
        }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertFalse(result.passed)
        assertTrue("exit code 1" in result.summary, result.summary)
        assertTrue("crash-new.txt" in result.summary, result.summary)
        assertFalse("crash-old.txt" in result.summary, result.summary)
        assertTrue(world.now < 10_000, "The runner waited ${world.now} ms after the exit")
    }

    /** Checks that verdicts of an earlier run are deleted before the processes start. */
    @Test
    fun oldVerdictsAreRemovedBeforeTheCellStarts() {
        val dir = cellDir()
        verdict(File(dir, "server"), "server", "pass")
        verdict(File(dir, "client"), "client", "pass")
        val world = FakeWorld()
        val found = mutableListOf<String>()
        world.onStart("server") { serverDir ->
            found += File(dir, "server/joincheck/server.json").takeIf { it.exists() }?.path.orEmpty()
            found += File(dir, "client/joincheck/client.json").takeIf { it.exists() }?.path.orEmpty()
            serverDone(serverDir)
        }

        val result = world.runner(TIMEOUT).run(cell, dir, launches)

        assertEquals(listOf("", ""), found)
        assertFalse(result.passed, result.summary)
    }

    /** Checks that a timeout names the step that a running verdict waits for. */
    @Test
    fun timeoutNamesTheWaitingStep() {
        val world = FakeWorld()
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "running", "to_server")
        }
        world.onStart("client") { dir -> verdict(dir, "client", "running", "request") }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertFalse(result.passed)
        assertTrue("timed out" in result.summary, result.summary)
        assertTrue("request" in result.summary, result.summary)
        assertTrue("to_server" in result.summary, result.summary)
        assertTrue(world.now >= TIMEOUT)
    }

    /** Checks that each started process is stopped after a pass, a failure, a timeout, an early exit and an exception. */
    @Test
    fun everyProcessIsStoppedWhateverTheResult() {
        val scenarios = mapOf<String, (FakeWorld) -> Unit>(
            "pass" to { world ->
                world.onStart("server") { dir ->
                    serverDone(dir)
                    verdict(dir, "server", "pass")
                }
                world.onStart("client") { dir -> verdict(dir, "client", "pass") }
            },
            "fail" to { world ->
                world.onStart("server") { dir -> serverDone(dir) }
                world.onStart("client") { dir ->
                    verdict(dir, "client", "fail", steps = """{"name":"handshake","pass":false,"millis":1,"detail":"none"}""")
                }
            },
            "timeout" to { world -> world.onStart("server") { dir -> serverDone(dir) } },
            "early exit" to { world ->
                world.onStart("server") { dir -> serverDone(dir) }
                world.onStart("client") { world.at(world.now + 1_000) { world.process("client").exit(3) } }
            },
            "exception" to { world ->
                world.onStart("server") { dir -> serverDone(dir) }
                world.onStart("client") { throw IllegalStateException("The client cannot start") }
            },
        )

        for ((name, setUp) in scenarios) {
            val world = FakeWorld()
            setUp(world)
            runCatching { world.runner(TIMEOUT).run(cell, File(root, name), launches) }

            assertTrue(world.processes.isNotEmpty(), name)
            for (process in world.processes.values) {
                assertTrue(process.stopCalls > 0, "$name: ${process.name} got no stop()")
                assertFalse(process.isAlive, "$name: ${process.name} is still alive")
            }
        }
    }

    /** Checks that a process whose stop and kill throw does not keep the other process from being stopped. */
    @Test
    fun aProcessThatCannotBeStoppedDoesNotKeepTheOthersRunning() {
        val world = FakeWorld()
        world.failing += "client"
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "pass")
        }
        world.onStart("client") { dir -> verdict(dir, "client", "pass") }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        val server = world.process("server")
        assertTrue(world.process("client").stopCalls > 0)
        assertTrue(server.stopCalls > 0, "The server got no stop()")
        assertFalse(server.isAlive)
        assertFalse(result.passed, result.summary)
        assertTrue("the client could not be stopped" in result.summary, result.summary)
    }

    /** Checks that a failed step seen before an exit stays in the summary, before the exit. */
    @Test
    fun aFailedStepComesBeforeALaterExit() {
        val world = FakeWorld()
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "running", "join_done")
        }
        world.onStart("client") { dir ->
            world.at(world.now + 1_000) {
                verdict(dir, "client", "fail", steps = """{"name":"request_reply","pass":false,"millis":10,"detail":"The reply is 3"}""")
            }
            world.at(world.now + 3_000) { world.process("server").exit(1) }
        }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertFalse(result.passed)
        val step = result.summary.indexOf("the client step request_reply failed: The reply is 3")
        val exit = result.summary.indexOf("the server exited with exit code 1")
        assertTrue(step >= 0 && exit > step, result.summary)
    }

    /** Checks that a failed verdict written just before the exit of its process wins over the exit. */
    @Test
    fun aFailedVerdictWrittenWithTheExitStaysInTheSummary() {
        val world = FakeWorld()
        world.onStart("server") { dir -> serverDone(dir) }
        world.onStart("client") { dir ->
            world.at(world.now + 1_000) {
                verdict(dir, "client", "fail", steps = """{"name":"handshake","pass":false,"millis":10,"detail":"No hello"}""")
                world.process("client").exit(1)
            }
        }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        val step = result.summary.indexOf("the client step handshake failed: No hello")
        val exit = result.summary.indexOf("the client exited with exit code 1")
        assertTrue(step >= 0 && exit > step, result.summary)
    }

    /**
     * @return a cell folder below the temporary folder
     */
    private fun cellDir(): File = File(root, "fabric-fabric")

    /**
     * A fake process that a test can end.
     *
     * @property name the name that the runner gave to the process
     * @property failing whether [stop] and [kill] throw and leave the process running
     */
    private class FakeProcess(val name: String, val failing: Boolean) : RunningProcess {

        /** The number of calls of [stop]. */
        var stopCalls = 0

        private var code: Int? = null

        /** `true` until the process has an exit code. */
        override val isAlive: Boolean
            get() = code == null

        /** The exit code, or `null` while the process runs. */
        override val exitCode: Int?
            get() = code

        /**
         * Ends the process with an exit code.
         *
         * @param exitCode the exit code
         */
        fun exit(exitCode: Int) {
            code = exitCode
        }

        /** Counts the call and ends the process with code 0 if it still runs, or throws if the process is failing. */
        override fun stop() {
            stopCalls++
            check(!failing) { "The $name cannot be stopped" }
            if (code == null) {
                code = 0
            }
        }

        /** Ends the process with code 137 if it still runs, or throws if the process is failing. */
        override fun kill() {
            check(!failing) { "The $name cannot be killed" }
            if (code == null) {
                code = 137
            }
        }
    }

    /**
     * A fake clock, sleep and process starter. Sleeping moves the clock and runs the actions that are due.
     */
    private class FakeWorld {

        /** The current time in milliseconds. */
        var now = 0L

        /** The started processes by name. */
        val processes = linkedMapOf<String, FakeProcess>()

        /** The start time of each process by name. */
        val startTimes = mutableMapOf<String, Long>()

        /** The names of the processes whose stop and kill throw. */
        val failing = mutableSetOf<String>()

        private val actions = mutableListOf<Pair<Long, () -> Unit>>()
        private val starts = mutableMapOf<String, (File) -> Unit>()

        /**
         * Sets what happens when a process starts.
         *
         * @param name the name of the process
         * @param action the action, which gets the folder of the process
         */
        fun onStart(name: String, action: (File) -> Unit) {
            starts[name] = action
        }

        /**
         * Runs an action when the clock reaches a time.
         *
         * @param time the time in milliseconds
         * @param action the action
         */
        fun at(time: Long, action: () -> Unit) {
            actions += time to action
        }

        /**
         * Gives a started process.
         *
         * @param name the name of the process
         * @return the process
         */
        fun process(name: String): FakeProcess = processes.getValue(name)

        /**
         * Creates a runner on this world.
         *
         * @param timeoutMillis the timeout of the cell
         * @return the runner
         */
        fun runner(timeoutMillis: Long): JoinCheckRunner {
            val starter = ProcessStarter { name, _, dir ->
                startTimes[name] = now
                starts[name]?.invoke(dir)
                FakeProcess(name, name in failing).also { processes[name] = it }
            }

            return JoinCheckRunner(starter, { now }, timeoutMillis, ::sleep)
        }

        /**
         * Moves the clock and runs the actions that are due, in the order of their times.
         *
         * @param millis the time to sleep
         */
        private fun sleep(millis: Long) {
            now += millis
            while (true) {
                val due = actions.filter { it.first <= now }.minByOrNull { it.first } ?: break
                actions.remove(due)
                due.second()
            }
        }
    }

    private companion object {

        /** The timeout of a cell in the tests. */
        const val TIMEOUT = 60_000L

        /**
         * Writes the start line of a server to its console output.
         *
         * @param dir the game folder of the server
         */
        fun serverDone(dir: File) {
            dir.mkdirs()
            File(dir, JoinCheckRunner.CONSOLE_LOG).appendText("[Server thread/INFO]: Done (1.234s)! For help, type \"help\"\n")
        }

        /**
         * Writes a verdict file.
         *
         * @param dir the game folder
         * @param side `server` or `client`
         * @param state the state in the file
         * @param waiting the waiting step, or `null`
         * @param steps the JSON of the steps, without brackets
         */
        fun verdict(dir: File, side: String, state: String, waiting: String? = null, steps: String = "") {
            val folder = File(dir, "joincheck").apply { mkdirs() }
            val waitingJson = waiting?.let { "\"$it\"" } ?: "null"
            File(folder, "$side.json").writeText(
                """{"cell":"fabric-fabric","side":"$side","state":"$state","waiting":$waitingJson,"steps":[$steps]}"""
            )
        }
    }
}
