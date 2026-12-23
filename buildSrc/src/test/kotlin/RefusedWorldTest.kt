import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests how [RefusedWorld] judges a server run.
 */
class RefusedWorldTest {

    @TempDir
    lateinit var runDir: File

    /**
     * Makes the run folder and the log of a server that refused the world.
     */
    @BeforeEach
    fun prepare() {
        RefusedWorld.prepare(runDir, emptyList(), RefusedWorld.SAVED_WORLD)
        prepareLog()
    }

    /**
     * Writes the log of a server that refused the world.
     */
    private fun prepareLog() {
        log("${RefusedWorld.ERROR} and more:\n - a: it has no addon.json\nset '${RefusedWorld.SETTING}' to false")
    }

    /**
     * Writes the log of the server.
     *
     * @param text the text of the log
     */
    private fun log(text: String) {
        runDir.resolve("logs").mkdirs()
        runDir.resolve("logs/latest.log").writeText(text)
    }

    /**
     * Judges the run with the saved world.
     *
     * @param exitCode the exit code of the server
     * @param addonIds the IDs that the error must name
     * @return what is wrong
     */
    private fun judge(exitCode: Int, addonIds: List<String>): List<String> =
        RefusedWorld.problems(runDir, exitCode, addonIds, RefusedWorld.SAVED_WORLD, emptySet())

    /**
     * Checks that a new world passes with the lock file that the game makes, and fails with a `level.dat`.
     */
    @Test
    fun aNewWorldMayOnlyHaveItsLockFile() {
        RefusedWorld.prepare(runDir, emptyList(), emptyMap())
        prepareLog()
        val world = runDir.resolve("world").apply { mkdirs() }
        world.resolve(RefusedWorld.LOCK_FILE).writeText("")

        assertEquals(emptyList<String>(), RefusedWorld.problems(runDir, 1, listOf("a"), emptyMap(), setOf(RefusedWorld.LOCK_FILE)))

        world.resolve("level.dat").writeText("")
        assertEquals(1, RefusedWorld.problems(runDir, 1, listOf("a"), emptyMap(), setOf(RefusedWorld.LOCK_FILE)).size)
    }

    /**
     * Checks that a refusal that touches nothing passes.
     */
    @Test
    fun aRefusalPasses() {
        assertEquals(emptyList<String>(), judge(1, listOf("a")))
    }

    /**
     * Checks that a wrong exit code, an addon that is not named, a missing error and a crash report fail.
     */
    @Test
    fun aWrongEndFails() {
        assertEquals(1, judge(0, listOf("a")).size)
        assertEquals(1, judge(1, listOf("a", "b")).size)

        runDir.resolve("crash-reports").mkdirs()
        runDir.resolve("crash-reports/crash.txt").writeText("crash")
        assertEquals(1, judge(1, listOf("a")).size)

        log("Done!")
        assertEquals(2, judge(1, listOf("a")).size)
    }

    /**
     * Checks that a new, a changed, a rewritten and a deleted file of the world fail.
     */
    @Test
    fun aTouchedWorldFails() {
        val world = runDir.resolve("world")
        world.resolve("session.lock").writeText("")
        world.resolve("level.dat").writeText("level data")
        world.resolve("region/r.0.0.mca").delete()

        val problems = judge(1, listOf("a"))

        assertEquals(3, problems.size)
        assertTrue(listOf("session.lock", "level.dat", "region/r.0.0.mca").all { name -> problems.any { it.endsWith("world/$name") } })
    }
}
