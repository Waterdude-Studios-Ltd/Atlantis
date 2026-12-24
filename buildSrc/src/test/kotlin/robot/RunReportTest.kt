package robot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the report of a cell and the messages of the checks.
 */
class RunReportTest {

    private val cell = RobotCell.ALL.first()

    /** Checks that a run without a scenario fails, because a wrong tag would pass otherwise. */
    @Test
    fun aRunWithoutAScenarioFails() {
        val report = RunReport(cell, 1)

        assertEquals(listOf("FAIL neoforge-pixelmon after 9 s: no scenario has these tags and this name."), report.lines(9))
    }

    /** Checks the lines of a run that passed, with a note and the mean time of a scenario. */
    @Test
    fun aPassTellsItsNotesAndTimes() {
        val report = RunReport(cell, 2)
        report.note("Join 1 failed.")
        report.add(ScenarioResult("a.feature:3", "One", 1, 1.0, null))
        report.add(ScenarioResult("a.feature:3", "One", 2, 2.0, null))

        assertEquals(
            listOf("PASS neoforge-pixelmon in 90 s: 1 scenario in 2 rounds.", "  NOTE Join 1 failed.", "    1.5 s a.feature:3 One (2 of 2 passed)"),
            report.lines(90),
        )
    }

    /** Checks that one failure in one round fails the run, and that the line names the round and the step. */
    @Test
    fun oneFailedRoundFailsTheRun() {
        val report = RunReport(cell, 2)
        report.add(ScenarioResult("a.feature:3", "One", 1, 1.0, null))
        report.add(ScenarioResult("a.feature:3", "One", 2, 1.0, "Then x: The cursor must hold 5 Leftovers."))

        val lines = report.lines(90)
        assertEquals("FAIL neoforge-pixelmon after 90 s: 1 of 2 failed (1 scenario in 2 rounds).", lines[0])
        assertEquals("  FAIL a.feature:3 One, round 2: Then x: The cursor must hold 5 Leftovers.", lines[1])
    }

    /** Checks that a value that is wrong on only one side fails, and that the message tells both. */
    @Test
    fun bothSidesMustBeRight() {
        checkBothSides("The cursor", "hold", "5 Leftovers", "5 Leftovers", "5 Leftovers")

        for ((seen, real) in listOf("4 Leftovers" to "5 Leftovers", "5 Leftovers" to "4 Leftovers")) {
            val error = assertThrows(CheckFailure::class.java) { checkBothSides("The cursor", "hold", "5 Leftovers", seen, real) }
            assertEquals("The cursor must hold 5 Leftovers. The player sees $seen, and the server has $real.", error.message)
        }
    }

    /** Checks that an answer with an error fails with it, and so does a text that is no JSON. */
    @Test
    fun anAnswerWithAnErrorFails() {
        assertEquals("1", readAnswer("{\"a\":\"1\"}")["a"].asString)
        assertEquals("No item has the name 'X'.", assertThrows(CheckFailure::class.java) { readAnswer("{\"error\":\"No item has the name 'X'\"}") }.message)
        assertTrue("Unknown command" in assertThrows(CheckFailure::class.java) { readAnswer("Unknown command") }.message.orEmpty())
    }
}
