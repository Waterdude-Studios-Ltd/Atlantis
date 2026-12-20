package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the `addonRuns { }` extension of the settings plugin.
 */
class AddonRunsExtensionTest {

    /**
     * Checks that an extension without a selected cell gives Fabric with no integration and needs no NeoForge.
     */
    @Test
    fun noSelectionGivesTheDefaultCell() {
        val runs = extension()

        assertEquals(setOf(Cell.DEFAULT), runs.cells)
        assertFalse(runs.needsNeoForge)
    }

    /**
     * Checks that selected cells come in the order of [Cell.valid], and that a NeoForge client makes the build need
     * NeoForge.
     */
    @Test
    fun selectedCellsComeInMatrixOrder() {
        val runs = extension()

        runs.cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)
        runs.cell(Platform.FABRIC, Integration.COBBLEMON)

        assertEquals(listOf(Cell(Platform.FABRIC, Integration.COBBLEMON), Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)), runs.cells.toList())
        assertTrue(runs.needsNeoForge)
    }

    /**
     * Checks that extra mods and plugins reach only the cells that their filter selects.
     */
    @Test
    fun extraArtifactsReachOnlyTheirCells() {
        val runs = extension()

        runs.extraMods({ it.platform.loader == Platform.NEOFORGE }, "example:neoforge-mod:1.0")
        runs.extraMods({ it.integration == Integration.COBBLEMON }, "example:cobblemon-addon:1.0")
        runs.extraPlugins({ it.platform.isArclight }, "example:plugin:1.0")

        assertEquals(listOf("example:neoforge-mod:1.0", "example:cobblemon-addon:1.0"), runs.extraModsOf(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.COBBLEMON)))
        assertEquals(emptyList<Any>(), runs.extraModsOf(Cell.DEFAULT))
        assertEquals(listOf("example:plugin:1.0"), runs.extraPluginsOf(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)))
        assertEquals(emptyList<Any>(), runs.extraPluginsOf(Cell(Platform.NEOFORGE, Integration.NONE)))
    }

    /**
     * Checks that the selection cannot change after the settings plugin locks it.
     */
    @Test
    fun aLockedSelectionRefusesChanges() {
        val runs = extension()
        runs.lock()

        val error = assertThrows(GradleException::class.java) { runs.allCells() }

        assertEquals("addonRuns can change only in settings.gradle.kts, before the settings are evaluated.", error.message)
        assertEquals(setOf(Cell.DEFAULT), runs.cells)
    }

    /**
     * Makes an extension with the plugin's default versions.
     *
     * @return the extension
     */
    private fun extension(): AddonRunsExtension = AddonRunsExtension(AddonVersions.load { null })
}
