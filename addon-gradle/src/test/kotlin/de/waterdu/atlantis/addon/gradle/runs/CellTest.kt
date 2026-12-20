package de.waterdu.atlantis.addon.gradle.runs

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Tests the cells of the addon run matrix.
 */
class CellTest {

    /**
     * Checks that only Pixelmon on a Fabric runtime and Vault without Arclight are refused, so that 12 cells stay valid,
     * Cobblemon on Arclight Fabric among them.
     */
    @Test
    fun exactlyTheImpossibleCellsAreRefused() {
        val refused = all().filter { it.refusal() != null }.toSet()

        val expected = setOf(
            Cell(Platform.FABRIC, Integration.PIXELMON),
            Cell(Platform.ARCLIGHT_FABRIC, Integration.PIXELMON),
            Cell(Platform.NEOFORGE, Integration.VAULT),
            Cell(Platform.FABRIC, Integration.VAULT)
        )
        assertEquals(expected, refused)
        assertNull(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON).refusal())
        assertEquals(all() - expected, Cell.valid())
        assertEquals(12, Cell.valid().size)
    }

    /**
     * Checks that the message of a refused cell names the cell and says why it cannot run.
     */
    @Test
    fun refusalNamesTheCellAndTheReason() {
        assertEquals(
            "Pixelmon has no Fabric build, so the cell Fabric × Pixelmon cannot run.",
            Cell(Platform.FABRIC, Integration.PIXELMON).refusal()
        )
        assertEquals(
            "Pixelmon has no Fabric build, so the cell Arclight Fabric × Pixelmon cannot run.",
            Cell(Platform.ARCLIGHT_FABRIC, Integration.PIXELMON).refusal()
        )
        assertEquals(
            "Vault is a Bukkit plugin, which only Arclight loads, so the cell NeoForge × Vault cannot run.",
            Cell(Platform.NEOFORGE, Integration.VAULT).refusal()
        )
    }

    /**
     * Checks the ID, display name and task suffix of each cell, and that no two cells share one of them.
     */
    @Test
    fun idsAndTaskSuffixesAreUniqueAndStable() {
        val cell = Cell(Platform.NEOFORGE, Integration.PIXELMON)
        assertEquals("neoforge-pixelmon", cell.id)
        assertEquals("NeoForge, Pixelmon", cell.displayName)
        assertEquals("NeoforgePixelmon", cell.taskSuffix)

        val arclight = Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)
        assertEquals("arclight-neoforge-vault", arclight.id)
        assertEquals("Arclight NeoForge, Vault", arclight.displayName)
        assertEquals("ArclightNeoforgeVault", arclight.taskSuffix)

        val cells = all()
        assertEquals(cells.size, cells.map { it.id }.toSet().size)
        assertEquals(cells.size, cells.map { it.displayName }.toSet().size)
        assertEquals(cells.size, cells.map { it.taskSuffix }.toSet().size)
        assertEquals(Cell(Platform.FABRIC, Integration.NONE), Cell.DEFAULT)
    }

    /**
     * Gives every cell of the matrix, valid or not.
     *
     * @return the cells, in the order of the platforms and then of the integrations
     */
    private fun all(): List<Cell> = Platform.entries.flatMap { platform -> Integration.entries.map { Cell(platform, it) } }
}
