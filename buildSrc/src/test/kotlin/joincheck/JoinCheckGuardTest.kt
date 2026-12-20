package joincheck

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.channels.ClosedByInterruptException

/**
 * Tests the guards of the `joinCheck` task that need no game: the refusal outside the image and the handling of errors
 * of a cell.
 */
class JoinCheckGuardTest {

    private val cell = JoinCell.parse("fabric-fabric").single()

    /** Checks that the task refuses to run unless the image sets the variable to `1`, and names the script. */
    @Test
    fun refusesOutsideTheImage() {
        for (value in listOf(null, "", "0", "true")) {
            val error = assertThrows(GradleException::class.java) { JoinCheck.requireHeadless(value) }
            assertTrue("scripts/headless" in error.message.orEmpty(), error.message)
        }

        JoinCheck.requireHeadless("1")
    }

    /** Checks that an ordinary error of a cell becomes a failed result. */
    @Test
    fun anErrorFailsTheCell() {
        val result = JoinCheck.runGuarded(cell) { throw IllegalStateException("broken") }

        assertFalse(result.passed)
        assertTrue("broken" in result.summary, result.summary)
        assertEquals("fabric-fabric", result.cell)
    }

    /** Checks that an interrupt ends the run, whether it arrives as an exception or as the flag of the thread. */
    @Test
    fun anInterruptEndsTheRun() {
        assertThrows(InterruptedException::class.java) { JoinCheck.runGuarded(cell) { throw InterruptedException() } }
        assertThrows(ClosedByInterruptException::class.java) { JoinCheck.runGuarded(cell) { throw ClosedByInterruptException() } }

        Thread.currentThread().interrupt()
        try {
            assertThrows(java.io.IOException::class.java) { JoinCheck.runGuarded(cell) { throw java.io.IOException("cancelled") } }
        } finally {
            Thread.interrupted()
        }
    }
}
