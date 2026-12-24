package robot

import com.google.gson.JsonObject
import games.CONSOLE_LOG
import games.GameLog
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
 * Tests the start of the games, the join, and the waits of the steps with fake games and a fake clock.
 */
class GameSessionTest {

    /** The temporary folder of a test. */
    @TempDir
    lateinit var root: File

    /** Checks that the client starts after the server is ready, and that the server got the commands of the mod. */
    @Test
    fun theClientStartsWhenTheServerIsReady() {
        val games = FakeGames()

        games.session.start()

        assertEquals(listOf("server", "client"), games.started.map { it.first })
        assertTrue(games.clientStartedAt >= SERVER_START, "The client started at ${games.clientStartedAt}")
        assertEquals(GameSession.QUIET_WORLD + "gamerule pixelmonSpawning false", games.commands)
        val client = games.started.last().second
        assertTrue("-Datlantis.robot.port=25585" in client.jvmArgs, client.toString())
        assertEquals("Robot", client.args[client.args.indexOf("--username") + 1])
        assertEquals("localhost:25565", client.args[client.args.indexOf("--quickPlayMultiplayer") + 1])
        assertTrue(games.notes.isEmpty(), games.notes.toString())
    }

    /** Checks that a join that ended with the known error of Pixelmon is tried again, with a note and the old log. */
    @Test
    fun theKnownJoinErrorIsTriedAgain() {
        val games = FakeGames(SPECIES_ERROR, null)

        games.session.start()

        assertEquals(listOf("server", "client", "client"), games.started.map { it.first })
        assertEquals(listOf("client"), games.stopped)
        assertEquals(1, games.notes.size)
        assertTrue("SyncSpeciesPacket" in games.notes.single() && "console-join-1.log" in games.notes.single(), games.notes.single())
        assertTrue(SPECIES_ERROR in File(root, "cell/client/console-join-1.log").readText())
    }

    /** Checks that any other failed join fails the run at the first try, with the reason that the client shows. */
    @Test
    fun anyOtherFailedJoinFailsTheRun() {
        val games = FakeGames("Something else", null)

        val error = assertThrows(CheckFailure::class.java) { games.session.start() }

        assertTrue("Lost" in error.message.orEmpty(), error.message)
        assertEquals(1, games.started.count { it.first == "client" })
        assertTrue(games.notes.isEmpty(), games.notes.toString())
    }

    /** Checks that the known error does not start the client for ever. */
    @Test
    fun theKnownJoinErrorFailsAtTheLastTry() {
        val games = FakeGames(SPECIES_ERROR, SPECIES_ERROR, SPECIES_ERROR, null)

        assertThrows(CheckFailure::class.java) { games.session.start() }

        assertEquals(GameSession.JOIN_TRIES, games.started.count { it.first == "client" })
    }

    /** Checks that a wait ends at once with the exit code when a game ended, and not after its time. */
    @Test
    fun aGameThatEndsEndsTheWait() {
        val games = FakeGames()
        games.session.start()
        val before = games.now
        games.alive.remove("client")

        val error = assertThrows(CheckFailure::class.java) { games.session.awaitClient("x", { "y" }) { false } }

        assertTrue("The client ended with exit code 1" in error.message.orEmpty(), error.message)
        assertEquals(before, games.now)
    }

    /** Checks that a wait without success tells what it waited for and what was there. */
    @Test
    fun aWaitTellsWhatWasThere() {
        val games = FakeGames()
        games.session.start()
        val before = games.now

        val error = assertThrows(CheckFailure::class.java) { games.session.awaitClient("the inventory", { "The screen is '${it.screen}'" }) { false } }

        assertEquals("Waited 30 s for the inventory. The screen is 'Fake'.", error.message)
        assertTrue(games.now - before >= 30_000)
    }

    /** Checks that the stop ends the client before the server. */
    @Test
    fun theClientStopsFirst() {
        val games = FakeGames()
        games.session.start()

        games.session.stop()

        assertEquals(listOf("client", "server"), games.stopped)
        assertFalse(games.alive.any { true })
    }

    /**
     * Games that need time to start. Each start of the client takes the next join error.
     *
     * @param joinErrors what the console of each client says before it is disconnected, or `null` for a join
     */
    private inner class FakeGames(vararg joinErrors: String?) : ProcessStarter, Connections, GameLog {

        /** The time in milliseconds. */
        var now = 0L

        /** The names and settings of the started processes. */
        val started = mutableListOf<Pair<String, LaunchSpec>>()

        /** The names of the stopped processes. */
        val stopped = mutableListOf<String>()

        /** The names of the processes that run. */
        val alive = mutableSetOf<String>()

        /** The commands that the console got. */
        val commands = mutableListOf<String>()

        /** The notes for the report. */
        val notes = mutableListOf<String>()

        /** The time of the last start of the client. */
        var clientStartedAt = 0L

        private val errors = ArrayDeque(joinErrors.toList())
        private var error: String? = null
        private val plan = robotPlan(root)

        /** The session under test. */
        val session = GameSession(plan, this, this, this, notes::add, { now }, { now += it })

        /** Starts a fake process. */
        override fun start(name: String, spec: LaunchSpec, dir: File): RunningProcess {
            dir.mkdirs()
            started += name to spec
            alive += name
            if (name == "client") {
                clientStartedAt = now
                error = errors.removeFirstOrNull()
                File(dir, CONSOLE_LOG).writeText("start\n$error\n")
            }

            return FakeProcess(name)
        }

        /** Gives the console, which counts the commands. */
        override fun console(dir: File): ServerConsole = ServerConsole { command ->
            commands += command
            "{}"
        }

        /** Gives the robot after some time. */
        override fun robot(port: Int): RobotLink {
            if (now < clientStartedAt + CLIENT_START) {
                throw IOException("refused")
            }

            return RobotLink {
                JsonObject().apply {
                    addProperty("screen", "Fake")
                    addProperty("inWorld", error == null)
                    addProperty("disconnected", if (error == null) "" else "Lost")
                }
            }
        }

        /** Takes no lines. */
        override fun info(text: String) {}

        /** Takes no warnings. */
        override fun warn(text: String) {}

        /**
         * A process that runs until it is stopped.
         *
         * @property name the name of the process
         */
        private inner class FakeProcess(val name: String) : RunningProcess {

            /** Tells if it runs, and lets the server finish its start in time. */
            override val isAlive: Boolean
                get() {
                    if (name == "server" && now >= SERVER_START) {
                        File(root, "cell/server/$CONSOLE_LOG").writeText("Done (1.0s)!\n")
                    }
                    return name in alive
                }

            /** The exit code after the end. */
            override val exitCode: Int?
                get() = if (name in alive) null else 1

            /** Stops it. */
            override fun stop() {
                alive -= name
                stopped += name
            }

            /** Kills it. */
            override fun kill() = stop()

            /** Dumps nothing. */
            override fun dumpThreads() {}
        }
    }

    private companion object {
        const val SERVER_START = 5_000L
        const val CLIENT_START = 3_000L
        const val SPECIES_ERROR = "Failed to decode packet: com.pixelmonmod.pixelmon.comm.packetHandlers.sync.SyncSpeciesPacket"
    }
}
