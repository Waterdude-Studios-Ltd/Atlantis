package joincheck

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the reading of verdict files.
 */
class VerdictTest {

    @TempDir
    lateinit var dir: File

    /** Checks a passed verdict with its steps. */
    @Test
    fun passFileReadsWithSteps() {
        val verdict = readVerdict(resource("verdict-pass.json"))!!
        assertEquals("client", verdict.side)
        assertEquals(State.PASS, verdict.state)
        assertNull(verdict.waiting)
        assertEquals(listOf(Step("join", true, 4210, "joined"), Step("request", true, 4390, "echo")), verdict.steps)
    }

    /** Checks a running verdict that names its waiting step. */
    @Test
    fun runningFileNamesTheWaitingStep() {
        val verdict = readVerdict(resource("verdict-running.json"))!!
        assertEquals(State.RUNNING, verdict.state)
        assertEquals("request", verdict.waiting)
        assertEquals(1, verdict.steps.size)
    }

    /** Checks that any text is accepted as the waiting step, such as join_done. */
    @Test
    fun waitingAcceptsAnyString() {
        val file = File(dir, "server.json").apply {
            writeText("""{"cell":"c","side":"server","state":"running","waiting":"join_done","steps":[]}""")
        }
        assertEquals("join_done", readVerdict(file)!!.waiting)
    }

    /** Checks that a failed verdict reads as FAIL. */
    @Test
    fun failFileReadsAsFail() {
        val file = File(dir, "server.json").apply {
            writeText("""{"cell":"c","side":"server","state":"fail","waiting":null,"steps":[{"name":"x","pass":false,"millis":5,"detail":null}]}""")
        }
        val verdict = readVerdict(file)!!
        assertEquals(State.FAIL, verdict.state)
        assertEquals(false, verdict.steps.single().pass)
    }

    /** Checks that a half written file reads as null. */
    @Test
    fun truncatedFileReadsAsNull() {
        val text = resource("verdict-pass.json").readText()
        val file = File(dir, "client.json").apply { writeText(text.substring(0, text.length / 2)) }
        assertNull(readVerdict(file))
    }

    /** Checks that a missing file and an empty file read as null. */
    @Test
    fun missingAndEmptyFilesReadAsNull() {
        assertNull(readVerdict(File(dir, "none.json")))
        assertNull(readVerdict(File(dir, "empty.json").apply { writeText("") }))
    }

    /** Finds a test resource as a file. */
    private fun resource(name: String): File {
        val url = javaClass.getResource("/joincheck/$name")
        assertNotNull(url)
        return File(url!!.toURI())
    }
}
