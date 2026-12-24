package robot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the cells, and how the scenarios of a cell are found.
 */
class RobotCellTest {

    /** The temporary folder of a test. */
    @TempDir
    lateinit var root: File

    /** Checks that a blank list gives all cells, and that names give their cells. */
    @Test
    fun aListNamesItsCells() {
        assertEquals(RobotCell.ALL, RobotCell.parse(" "))
        assertEquals(listOf("neoforge-pixelmon"), RobotCell.parse(" neoforge-pixelmon ,").map { it.name })
    }

    /** Checks that an unknown name fails with the valid names, and so does a list with only commas. */
    @Test
    fun anUnknownCellFailsWithTheValidNames() {
        for (list in listOf("neoforge-digimon", ",")) {
            val error = assertThrows(IllegalArgumentException::class.java) { RobotCell.parse(list) }
            assertTrue("neoforge-pixelmon" in error.message.orEmpty(), error.message)
        }
    }

    /** Checks that only the known error of Pixelmon counts as one, and no other disconnection. */
    @Test
    fun onlyTheSpeciesErrorOfPixelmonIsKnown() {
        val line = "[Netty Epoll Client IO #0/ERROR] [Pixelmon/]: Failed to decode packet: com.pixelmonmod.pixelmon.comm.packetHandlers.sync."

        assertNotNull(Integration.PIXELMON.knownJoinError("a\n${line}SyncSpeciesPacket\nb"))
        assertNull(Integration.PIXELMON.knownJoinError("a\n${line}SyncMovesPacket\nb"))
        assertNull(Integration.PIXELMON.knownJoinError("Client disconnected with reason: Timed out"))
    }

    /** Checks that a scenario without the tag of a cell is found, also as an outline, and that the tag of its feature counts. */
    @Test
    fun aScenarioWithoutACellIsFound() {
        File(root, "a").mkdirs()
        File(root, "a/tagged.feature").writeText("@neoforge-pixelmon @slow\nFeature: A\n\n  Scenario: One\n\n  @other\n  Scenario: Two\n")
        File(root, "a/untagged.feature").writeText("@slow\nFeature: B\n\n  Scenario: Three\n\n  @neoforge-pixelmon\n  Scenario: Four\n\n  Scenario Outline: Five\n")
        File(root, "b.feature").writeText("Feature: C\n  Scenario Template: Six\n    @neoforge-pixelmon\n    Examples:\n  Example: Seven\n")

        assertEquals(
            listOf("a/untagged.feature:4 Three", "a/untagged.feature:9 Five", "b.feature:2 Six", "b.feature:5 Seven"),
            scenariosWithoutCell(root),
        )
    }

    /** Checks that the tags of the caller only choose among the scenarios of the cell. */
    @Test
    fun theTagsOfTheCallerNarrowTheCell() {
        val cell = RobotCell.ALL.first()

        assertEquals("@neoforge-pixelmon", tagExpression(cell, ""))
        assertEquals("@neoforge-pixelmon and (@a or @b)", tagExpression(cell, "@a or @b"))
    }
}
