package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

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
     * Checks that a string that names a file, not a module, fails at once with the hint to pass a `File`, and that a
     * `File` and a module notation pass.
     */
    @Test
    fun aPathStringNamesTheFileHint() {
        val runs = extension()

        listOf("libs/x.jar", "C:\\libs\\x.jar", "x").forEach { notation ->
            val mods = assertThrows(GradleException::class.java) { runs.extraMods({ true }, notation) }
            assertEquals("extraMods reads \"$notation\" as a dependency notation, group:name:version. To install a file, pass a File, for example file(\"libs/x.jar\").", mods.message)
        }
        val plugins = assertThrows(GradleException::class.java) { runs.extraPlugins({ true }, "plugins/Economy.jar") }
        assertTrue(plugins.message.orEmpty().startsWith("extraPlugins reads \"plugins/Economy.jar\" as a dependency notation"), plugins.message)

        runs.extraMods({ true }, File("libs/x.jar"))
        runs.extraMods({ true }, "example:mod:1.0")
        assertEquals(listOf(File("libs/x.jar"), "example:mod:1.0"), runs.extraModsOf(Cell.DEFAULT))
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
