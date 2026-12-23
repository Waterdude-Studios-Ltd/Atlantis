package joincheck

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * Tests the cells and their selection.
 */
class JoinCellTest {

    /** Checks the 16 names in their order. */
    @Test
    fun allHasTheSixteenCellsInOrder() {
        assertEquals(
            listOf(
                "neoforge-neoforge", "fabric-fabric", "fabric-neoforge", "neoforge-fabric",
                "vanilla-neoforge", "vanilla-fabric", "neoforge-vanilla", "fabric-vanilla",
                "neoforge-single", "fabric-single", "neoforge-reconfigure", "fabric-reconfigure",
                "neoforge-crash", "fabric-crash", "neoforge-reopen", "fabric-reopen",
            ),
            JoinCell.ALL.map { it.name },
        )
    }

    /** Checks that a list picks the named cells in the order given. */
    @Test
    fun parseSelectsNamedCells() {
        assertEquals(listOf("fabric-neoforge", "neoforge-single"), JoinCell.parse("fabric-neoforge, neoforge-single").map { it.name })
    }

    /** Checks that no list and a blank list give every cell. */
    @Test
    fun parseWithoutListGivesAll() {
        assertSame(JoinCell.ALL, JoinCell.parse(null))
        assertSame(JoinCell.ALL, JoinCell.parse("  "))
    }

    /** Checks that an unknown name fails and the message lists every valid name. */
    @Test
    fun parseRejectsUnknownNames() {
        val error = assertThrows(GradleException::class.java) { JoinCell.parse("nope") }
        assertTrue(error.message!!.contains("nope"))
        JoinCell.ALL.forEach { assertTrue(error.message!!.contains(it.name), it.name) }
    }

    /** Checks that a list without a name, such as a single comma, fails and the message lists every valid name. */
    @Test
    fun parseRejectsAListWithoutNames() {
        for (list in listOf(",", " , ,")) {
            val error = assertThrows(GradleException::class.java) { JoinCell.parse(list) }
            JoinCell.ALL.forEach { assertTrue(error.message!!.contains(it.name), "$list: ${it.name}") }
        }
    }

    /** Checks which verdict files each kind of cell waits for. */
    @Test
    fun expectedVerdictsSkipVanillaPeers() {
        assertEquals(setOf("server"), cell("vanilla-neoforge").expectedVerdicts)
        assertEquals(setOf("client"), cell("neoforge-vanilla").expectedVerdicts)
        assertEquals(setOf("server", "client"), cell("fabric-single").expectedVerdicts)
        assertEquals(setOf("server", "client"), cell("fabric-fabric").expectedVerdicts)
        assertEquals(setOf("server", "client"), cell("neoforge-reconfigure").expectedVerdicts)
    }

    /** Checks the flag of the reconfigure cells. */
    @Test
    fun onlyReconfigureCellsReconfigure() {
        assertEquals(listOf("neoforge-reconfigure", "fabric-reconfigure", "neoforge-reopen", "fabric-reopen"), JoinCell.ALL.filter { it.reconfigure }.map { it.name })
    }

    /** Checks the flag of the cells that run twice. */
    @Test
    fun onlyCrashAndReopenCellsCrash() {
        assertEquals(listOf("neoforge-crash", "fabric-crash", "neoforge-reopen", "fabric-reopen"), JoinCell.ALL.filter { it.crash }.map { it.name })
        assertEquals(setOf("server", "client"), cell("fabric-crash").expectedVerdicts)
        assertEquals(setOf("server", "client"), cell("fabric-reopen").expectedVerdicts)
    }

    /** Finds a cell by name. */
    private fun cell(name: String): JoinCell = JoinCell.ALL.first { it.name == name }
}
