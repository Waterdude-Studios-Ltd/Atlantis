package joincheck

import games.CONSOLE_LOG
import games.LaunchSpec
import games.ProcessStarter
import games.RunningProcess
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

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

    /** Checks that a single-player cell starts only the client and reads both verdicts from its game folder. */
    @Test
    fun aSingleCellStartsOneProcessAndReadsBothVerdictsFromIt() {
        val single = JoinCell.parse("fabric-single").single()
        val dir = cellDir(single.name)
        val world = FakeWorld()
        world.onStart("client") { clientDir ->
            verdict(clientDir, "server", "running", "handshake", cell = single.name)
            verdict(clientDir, "client", "running", "to_client", cell = single.name)
            world.at(world.now + 20_000) { verdict(clientDir, "server", "pass", cell = single.name) }
            world.at(world.now + 21_000) { verdict(clientDir, "client", "pass", cell = single.name) }
        }

        val result = world.runner(TIMEOUT).run(single, dir, mapOf("client" to spec))

        assertTrue(result.passed, result.summary)
        assertEquals(listOf("client"), world.processes.keys.toList())
        assertFalse(File(dir, "server").exists(), "The cell has a server folder")
        assertTrue(File(dir, "client/options.txt").isFile)
        assertEquals(listOf("stop client"), world.events)
        assertTrue(world.now in 21_000 until TIMEOUT, "The cell ended at ${world.now} ms")
    }

    /**
     * Checks that only the client of a single-player cell gets Atlantis settings, which turn on the static Atlantis
     * level before the process starts, and the files of the check of a refused world, and that a client of another cell
     * keeps the defaults.
     */
    @Test
    fun onlyASingleCellTurnsOnTheStaticLevel() {
        val single = JoinCell.parse("neoforge-single").single()
        val world = FakeWorld()
        var singleSettings: String? = null
        var refusalFiles = false
        world.onStart("client") { clientDir ->
            singleSettings = File(clientDir, "config/atlantis/atlantis.aon").takeIf { it.isFile }?.readText()
            refusalFiles = File(clientDir, "config/atlantis/trident/broken.jar").isFile && File(clientDir, "saves/refused/level.dat").isFile
        }

        world.runner(TIMEOUT).run(single, cellDir(single.name), mapOf("client" to spec))

        assertEquals(JoinCheckRunner.SINGLE_SETTINGS, singleSettings)
        assertTrue(refusalFiles, "the client has no broken addon or no saved world to refuse")
        assertTrue("create_default_atlantis_level: true" in JoinCheckRunner.SINGLE_SETTINGS.lines())

        val pair = FakeWorld()
        var pairSettings: File? = null
        pair.onStart("server") { dir -> serverDone(dir) }
        pair.onStart("client") { clientDir -> pairSettings = File(clientDir, "config/atlantis/atlantis.aon") }
        pair.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertFalse(pairSettings!!.exists(), "a client of another cell gets Atlantis settings")
    }

    /** Checks that a cell with a vanilla client passes on the server verdict alone, and stops the client before the server. */
    @Test
    fun aVanillaClientCellStopsTheClientWhenTheServerVerdictPasses() {
        val vanilla = JoinCell.parse("vanilla-fabric").single()
        val world = FakeWorld()
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "running", "vanilla_joined", cell = vanilla.name)
        }
        world.onStart("client") {
            world.at(world.now + 12_000) { verdict(File(it.parentFile, "server"), "server", "pass", cell = vanilla.name) }
        }

        val result = world.runner(TIMEOUT).run(vanilla, cellDir(vanilla.name), launches)

        assertTrue(result.passed, result.summary)
        assertEquals(listOf("stop client", "stop server"), world.events)
        assertFalse(world.process("client").isAlive)
        assertTrue(world.now < 15_000, "The runner waited until ${world.now} ms")
    }

    /** Checks that a cell with a vanilla server reads only the client verdict, also when a server verdict file exists. */
    @Test
    fun aVanillaServerCellReadsOnlyTheClientVerdict() {
        val vanilla = JoinCell.parse("neoforge-vanilla").single()
        val world = FakeWorld()
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "fail", cell = vanilla.name, steps = """{"name":"stray","pass":false,"millis":1,"detail":"Not read"}""")
        }
        world.onStart("client") { dir ->
            verdict(dir, "client", "running", "held", cell = vanilla.name)
            world.at(world.now + 12_000) { verdict(dir, "client", "pass", cell = vanilla.name) }
        }

        val result = world.runner(TIMEOUT).run(vanilla, cellDir(vanilla.name), launches)

        assertTrue(result.passed, result.summary)
        assertFalse("stray" in result.summary, result.summary)
        assertTrue(world.now < 15_000, "The runner waited until ${world.now} ms")
    }

    /** Checks that an interrupt while the cell runs kills every started process and reaches the caller. */
    @Test
    fun anInterruptKillsEveryProcessAndIsRethrown() {
        val world = FakeWorld()
        world.onStart("server") { dir -> serverDone(dir) }
        world.onStart("client") { world.at(world.now + 1_000) { throw InterruptedException("cancelled") } }

        assertThrows(InterruptedException::class.java) { world.runner(TIMEOUT).run(cell, cellDir(), launches) }

        assertEquals(setOf("client", "server"), world.processes.keys)
        for (process in world.processes.values) {
            assertTrue(process.killCalls > 0, "${process.name} got no kill()")
            assertEquals(0, process.stopCalls, "${process.name} got a stop()")
            assertFalse(process.isAlive, "${process.name} is still alive")
        }
    }

    /** Checks that an interrupt while a process stops kills the other processes, sets the interrupt flag again and reaches the caller. */
    @Test
    fun anInterruptWhileAProcessStopsKillsTheOthersAndIsRethrown() {
        val world = FakeWorld()
        world.interruptedStops += "client"
        world.onStart("server") { dir ->
            serverDone(dir)
            verdict(dir, "server", "pass")
        }
        world.onStart("client") { dir -> verdict(dir, "client", "pass") }

        try {
            assertThrows(InterruptedException::class.java) { world.runner(TIMEOUT).run(cell, cellDir(), launches) }
            assertTrue(Thread.currentThread().isInterrupted, "The interrupt flag is not set")
        } finally {
            Thread.interrupted()
        }

        assertEquals(listOf("stop client", "kill client", "kill server"), world.events)
        world.processes.values.forEach { assertFalse(it.isAlive, "${it.name} is still alive") }
    }

    /**
     * Checks that a crash cell kills the server first and then the client when the server verdict passed, starts both again
     * with the property of the second run in the same folders, and judges only the verdicts of the second run.
     */
    @Test
    fun aCrashCellKillsBothAndRunsAgain() {
        val world = FakeWorld()
        val crash = JoinCell.parse("fabric-crash").single()
        val dir = cellDir("fabric-crash")
        var oldFiles: List<Boolean>? = null
        world.onStart("server") { folder ->
            if (world.specs.count { it.first == "server" } == 1) {
                File(folder, "world").mkdirs()
                world.at(world.now + 1_000) { serverDone(folder) }
                world.at(world.now + 5_000) { verdict(folder, "server", "pass", cell = "fabric-crash") }
            } else {
                oldFiles = listOf("joincheck/server.json", "console.log", "../client/joincheck/client.json").map { File(folder, it).exists() }
                world.at(world.now + 1_000) { serverDone(folder) }
                world.at(world.now + 6_000) { verdict(folder, "server", "pass", cell = "fabric-crash") }
            }
        }
        world.onStart("client") { folder ->
            verdict(folder, "client", "running", "synced_default", cell = "fabric-crash")
            if (world.specs.count { it.first == "client" } == 2) {
                world.at(world.now + 3_000) { verdict(folder, "client", "pass", cell = "fabric-crash") }
            }
        }

        val result = world.runner(TIMEOUT).run(crash, dir, launches)

        assertTrue(result.passed, result.summary)
        assertEquals(listOf("kill server", "kill client"), world.events.take(2))
        assertEquals(listOf(false, false, false), oldFiles)
        assertEquals(listOf("server", "client", "server", "client"), world.specs.map { it.first })
        assertEquals(listOf(false, false, true, true), world.specs.map { "-D${JoinCheckRunner.RESTARTED_PROPERTY}=true" in it.second.jvmArgs })
        assertTrue(File(dir, "server/world").isDirectory, "The world is gone")
        assertTrue(File(dir, "server/${JoinCheckRunner.BEFORE_CRASH}/joincheck/server.json").isFile, "The first verdict is gone")
        assertTrue(File(dir, "server/${JoinCheckRunner.BEFORE_CRASH}/console.log").isFile, "The first log is gone")
    }

    /** Checks that a crash cell whose first run fails ends there, and that the summary tells when it failed. */
    @Test
    fun aCrashCellThatFailsBeforeTheCrashDoesNotRunAgain() {
        val world = FakeWorld()
        val crash = JoinCell.parse("fabric-crash").single()
        world.onStart("server") { folder ->
            serverDone(folder)
            verdict(folder, "server", "fail", steps = """{"name":"arena_saved","pass":false,"millis":10,"detail":"No mark"}""", cell = "fabric-crash")
        }

        val result = world.runner(TIMEOUT).run(crash, cellDir("fabric-crash"), launches)

        assertFalse(result.passed)
        assertTrue("before the crash: the server step arena_saved failed: No mark" in result.summary, result.summary)
        assertEquals(2, world.specs.size)
    }

    /** Checks that each run of a crash cell has the whole timeout, and that the summary has the time of both. */
    @Test
    fun eachRunOfACrashCellHasTheWholeTimeout() {
        val world = FakeWorld()
        val crash = JoinCell.parse("fabric-crash").single()
        world.onStart("server") { folder ->
            world.at(world.now + 1_000) { serverDone(folder) }
            world.at(world.now + TIMEOUT - 10_000) { verdict(folder, "server", "pass", cell = "fabric-crash") }
        }
        world.onStart("client") { folder -> world.at(world.now + 10_000) { verdict(folder, "client", "pass", cell = "fabric-crash") } }

        val result = world.runner(TIMEOUT).run(crash, cellDir("fabric-crash"), launches)

        assertEquals("PASS fabric-crash in 100 s.", result.summary)
    }

    /** Checks that a reopen cell runs its one process twice, and that the settings of a single-player cell stay. */
    @Test
    fun aReopenCellRunsItsClientTwice() {
        val world = FakeWorld()
        val reopen = JoinCell.parse("neoforge-reopen").single()
        val settings = mutableListOf<String>()
        world.onStart("client") { folder ->
            settings += File(folder, "config/atlantis/atlantis.aon").readText()
            verdict(folder, "client", if (settings.size == 1) "running" else "pass", "synced_default", cell = reopen.name)
            world.at(world.now + 2_000) { verdict(folder, "server", "pass", cell = reopen.name) }
        }

        val result = world.runner(TIMEOUT).run(reopen, cellDir(reopen.name), mapOf("client" to spec))

        assertTrue(result.passed, result.summary)
        assertEquals(listOf("kill client", "stop client"), world.events)
        assertEquals(listOf(JoinCheckRunner.SINGLE_SETTINGS, JoinCheckRunner.SINGLE_SETTINGS), settings)
        assertEquals(listOf(false, true), world.specs.map { "-D${JoinCheckRunner.RESTARTED_PROPERTY}=true" in it.second.jvmArgs })
    }

    /** Checks that each process that still runs at a timeout writes a thread dump, and gets time for it before its stop. */
    @Test
    fun aTimeoutAsksForThreadDumpsBeforeTheStop() {
        val world = FakeWorld()
        world.onStart("server") { dir -> serverDone(dir) }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertTrue("timed out" in result.summary, result.summary)
        assertEquals(listOf("dump server", "dump client", "stop client", "stop server"), world.events)
        assertTrue(world.now >= TIMEOUT + JoinCheckRunner.DUMP_MILLIS, "The processes were stopped at ${world.now} ms")
    }

    /** Checks that a server that never finishes its start also writes a thread dump. */
    @Test
    fun aServerThatDoesNotStartWritesAThreadDump() {
        val world = FakeWorld()

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertTrue("the server did not finish its start" in result.summary, result.summary)
        assertEquals(listOf("dump server", "stop server"), world.events)
    }

    /** Checks that a dump that fails does not hide the timeout, and that no other result asks for a dump. */
    @Test
    fun aDumpThatFailsKeepsTheReasonOfTheTimeout() {
        val world = FakeWorld()
        world.failingDumps += "server"
        world.onStart("server") { dir -> serverDone(dir) }

        val result = world.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertTrue("timed out: the server wrote no verdict" in result.summary, result.summary)
        assertTrue("the server wrote no thread dump" in result.summary, result.summary)
        assertTrue("dump client" in world.events, world.events.toString())

        val exiting = FakeWorld()
        exiting.onStart("server") { dir -> serverDone(dir) }
        exiting.onStart("client") { exiting.at(exiting.now + 1_000) { exiting.process("client").exit(1) } }
        exiting.runner(TIMEOUT).run(cell, cellDir(), launches)

        assertTrue(exiting.events.none { it.startsWith("dump") }, exiting.events.toString())
    }

    /**
     * Gives the folder of a cell below the temporary folder.
     *
     * @param name the name of the cell
     * @return the cell folder
     */
    private fun cellDir(name: String = "fabric-fabric"): File = File(root, name)

    /**
     * A fake process that a test can end.
     *
     * @property name the name that the runner gave to the process
     * @property failing whether [stop] and [kill] throw and leave the process running
     * @property interruptStop whether [stop] throws [InterruptedException] and leaves the process running
     * @property failingDump whether [dumpThreads] throws
     * @property events the list that gets `stop <name>`, `kill <name>` and `dump <name>` for each call
     */
    private class FakeProcess(
        val name: String,
        val failing: Boolean,
        val interruptStop: Boolean,
        val failingDump: Boolean,
        val events: MutableList<String>,
    ) : RunningProcess {

        /** The number of calls of [stop]. */
        var stopCalls = 0

        /** The number of calls of [kill]. */
        var killCalls = 0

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

        /**
         * Counts the call and ends the process with code 0 if it still runs. Throws if the process is failing, and
         * throws [InterruptedException] if the stop is interrupted.
         */
        override fun stop() {
            stopCalls++
            events += "stop $name"
            if (interruptStop) {
                throw InterruptedException("The stop of the $name was interrupted")
            }

            check(!failing) { "The $name cannot be stopped" }
            if (code == null) {
                code = 0
            }
        }

        /** Counts the call and ends the process with code 137 if it still runs, or throws if the process is failing. */
        override fun kill() {
            killCalls++
            events += "kill $name"
            check(!failing) { "The $name cannot be killed" }
            if (code == null) {
                code = 137
            }
        }

        /** Records the call, or throws if the dump is failing. */
        override fun dumpThreads() {
            if (failingDump) {
                throw IOException("The $name gets no signal")
            }

            events += "dump $name"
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

        /** The name and the launch settings of each started process, in their order. */
        val specs = mutableListOf<Pair<String, LaunchSpec>>()

        /** The start time of each process by name. */
        val startTimes = mutableMapOf<String, Long>()

        /** The names of the processes whose stop and kill throw. */
        val failing = mutableSetOf<String>()

        /** The names of the processes whose stop throws [InterruptedException]. */
        val interruptedStops = mutableSetOf<String>()

        /** The names of the processes whose thread dump throws. */
        val failingDumps = mutableSetOf<String>()

        /** Each call of `stop`, `kill` and `dumpThreads`, as `stop <name>`, `kill <name>` or `dump <name>`, in their order. */
        val events = mutableListOf<String>()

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
            val starter = ProcessStarter { name, spec, dir ->
                specs += name to spec
                startTimes[name] = now
                starts[name]?.invoke(dir)
                FakeProcess(name, name in failing, name in interruptedStops, name in failingDumps, events).also { processes[name] = it }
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
            File(dir, CONSOLE_LOG).appendText("[Server thread/INFO]: Done (1.234s)! For help, type \"help\"\n")
        }

        /**
         * Writes a verdict file.
         *
         * @param dir the game folder
         * @param side `server` or `client`
         * @param state the state in the file
         * @param waiting the waiting step, or `null`
         * @param steps the JSON of the steps, without brackets
         * @param cell the name of the cell in the file
         */
        fun verdict(dir: File, side: String, state: String, waiting: String? = null, steps: String = "", cell: String = "fabric-fabric") {
            val folder = File(dir, "joincheck").apply { mkdirs() }
            val waitingJson = waiting?.let { "\"$it\"" } ?: "null"
            File(folder, "$side.json").writeText(
                """{"cell":"$cell","side":"$side","state":"$state","waiting":$waitingJson,"steps":[$steps]}"""
            )
        }
    }
}
