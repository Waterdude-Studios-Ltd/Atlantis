package games

import de.waterdu.atlantis.addon.gradle.RconClient
import org.gradle.api.logging.Logging
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.stream.Stream
import kotlin.concurrent.thread

/**
 * Tests the stop and kill of a [GameProcess] with a fake operating system process.
 */
class GameProcessTest {

    /** The temporary game folder of a test. */
    @TempDir
    lateinit var dir: File

    /** Checks that a kill that leaves the process alive throws, so that the runner reports the process. */
    @Test
    fun aKillThatLeavesTheProcessAliveThrows() {
        val process = FakeOsProcess(survivesKill = true)
        val game = GameProcess("client", process, dir, GradleGameLog("Test", Logging.getLogger(GameProcessTest::class.java)))

        val error = assertThrows(IllegalStateException::class.java) { game.kill() }

        assertTrue(process.forcedKills > 0, "The process got no forced kill")
        assertTrue("client" in error.message.orEmpty(), error.message)
        assertTrue(game.isAlive)
    }

    /** Checks that a kill that ends the process does not throw. */
    @Test
    fun aKillThatEndsTheProcessDoesNotThrow() {
        val process = FakeOsProcess(survivesKill = false)
        val game = GameProcess("server", process, dir, GradleGameLog("Test", Logging.getLogger(GameProcessTest::class.java)))

        game.kill()

        assertFalse(game.isAlive)
        assertEquals(137, game.exitCode)
    }

    /** Checks that a stop of a server with RCON logs in with its password and sends `stop`. */
    @Test
    fun aStopSendsTheCommandOverRcon() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            File(dir, "server.properties").writeText("enable-rcon=true\nrcon.port=${server.localPort}\nrcon.password=secret\n")
            val received = CopyOnWriteArrayList<String>()
            val worker = thread {
                server.accept().use { socket ->
                    val input = DataInputStream(socket.getInputStream())
                    repeat(2) {
                        val packet = RconClient.decode(ByteArray(Integer.reverseBytes(input.readInt())).also(input::readFully))
                        received += packet.payload
                        socket.getOutputStream().write(RconClient.encode(packet.id, RconClient.TYPE_RESPONSE, ""))
                    }
                }
            }

            GameProcess("server", FakeOsProcess(survivesKill = false), dir, GradleGameLog("Test", Logging.getLogger(GameProcessTest::class.java))).stop()
            worker.join(10_000)

            assertEquals(listOf("secret", "stop"), received.toList())
        }
    }

    /** Checks that a real JVM writes a thread dump to its log when it is asked, and keeps running. */
    @Test
    fun aRunningJvmWritesAThreadDump() {
        val source = File(dir, "Sleeper.java").apply {
            writeText("class Sleeper { public static void main(String[] args) throws Exception { System.out.println(\"ready\"); Thread.sleep(600_000); } }")
        }
        val java = File(System.getProperty("java.home"), "bin/java").path
        val log = File(dir, CONSOLE_LOG)
        val spec = LaunchSpec(java, source.path, emptyList(), emptyList(), emptyList())
        val game = GameProcessStarter(GradleGameLog("Test", Logging.getLogger(GameProcessTest::class.java))).start("client", spec, dir)
        try {
            awaitText(log, "ready")

            game.dumpThreads()

            awaitText(log, "Full thread dump")
            assertTrue(game.isAlive, "The dump ended the process")
        } finally {
            game.kill()
        }

        game.dumpThreads()
    }

    /**
     * Waits up to a minute until a file has a text.
     *
     * @param file the file
     * @param text the text
     */
    private fun awaitText(file: File, text: String) {
        val end = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
        while (!file.isFile || text !in file.readText()) {
            assertTrue(System.nanoTime() < end, "No '$text' in ${file.takeIf { it.isFile }?.readText()}")
            Thread.sleep(50)
        }
    }

    /**
     * A fake operating system process without child processes, which ends on a forced kill unless [survivesKill].
     *
     * @property survivesKill whether the process keeps running after a forced kill
     */
    private class FakeOsProcess(val survivesKill: Boolean) : Process() {

        /** The number of forced kills. */
        var forcedKills = 0

        private var alive = true

        /** Gives a stream that takes all input. */
        override fun getOutputStream(): OutputStream = OutputStream.nullOutputStream()

        /** Gives an empty output stream of the process. */
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        /** Gives an empty error stream of the process. */
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        /** Gives the exit code at once, because a test never waits for an end. */
        override fun waitFor(): Int = 0

        /** Returns at once with whether the process ended. */
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = !alive

        /** Gives 137 after the end, and throws while the process runs. */
        override fun exitValue(): Int {
            check(!alive) { "The process runs" }
            return 137
        }

        /** Does nothing, like a process that ignores the signal to end. */
        override fun destroy() {
        }

        /** Counts the kill and ends the process unless it survives kills. */
        override fun destroyForcibly(): Process {
            forcedKills++
            if (!survivesKill) {
                alive = false
            }

            return this
        }

        /** Gives `true` while the process runs. */
        override fun isAlive(): Boolean = alive

        /** Gives no child processes. */
        override fun descendants(): Stream<ProcessHandle> = Stream.empty()
    }
}
