package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the game folders and ports of the cells, and how `addonReload` and `addonStop` find their server.
 */
class RunFoldersTest {

    /**
     * Checks that each cell has its own server folder and its own server and RCON ports, that no port is a default port
     * of Minecraft, and that cells with the same client share its folder.
     */
    @Test
    fun eachCellHasItsOwnFolderAndPorts() {
        val cells = Cell.valid()

        cells.forEach { cell -> assertEquals("run/${cell.id}/server", RunFolders.server(cell)) }
        assertEquals(cells.size, cells.map { RunFolders.server(it) }.toSet().size)
        val ports = cells.flatMap { listOf(RunFolders.serverPort(it), RunFolders.rconPort(it)) }
        assertEquals(ports.size, ports.toSet().size, "no two cells share a port")
        assertFalse(MINECRAFT_PORT in ports, "no cell uses the default server port")
        assertFalse(RCON_PORT in ports, "no cell uses the default RCON port")

        assertEquals(25610, RunFolders.serverPort(Cell.DEFAULT))
        assertEquals(25611, RunFolders.rconPort(Cell.DEFAULT))
        assertEquals(25602, RunFolders.serverPort(Cell(Platform.NEOFORGE, Integration.PIXELMON)))
        assertEquals(25626, RunFolders.serverPort(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)))

        assertEquals("run/neoforge-pixelmon/client", RunFolders.client(Cell(Platform.NEOFORGE, Integration.PIXELMON)))
        assertEquals("run/neoforge-pixelmon/client", RunFolders.client(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)))
        assertEquals("run/fabric-none/client", RunFolders.client(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)))
        assertEquals("run/fabric-cobblemon/client", RunFolders.client(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON)))
    }

    /**
     * Checks that a named cell wins over the active run, that the active run wins over the run of the plugin before
     * cells, which counts only if its `server.properties` exists, and that a single selected cell needs neither.
     */
    @Test
    fun theTargetIsTheNamedCellThenTheActiveRun(@TempDir dir: File) {
        val fabric = Cell.DEFAULT
        val arclight = Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
        val cells = setOf(fabric.id, arclight.id)
        val activeRun = dir.resolve("build/addon/active-run")
        val legacy = dir.resolve("run/server/server.properties")

        assertNull(RunTarget.resolve(dir, null, activeRun, cells, null), "nothing is active")
        assertNull(RunTarget.resolve(dir, null, activeRun, cells, legacy), "the run before cells has no server.properties")
        legacy.parentFile.mkdirs()
        legacy.writeText("enable-rcon=true\n")
        assertEquals(legacy, RunTarget.resolve(dir, null, activeRun, cells, legacy)?.serverProperties)
        assertEquals(dir.resolve("run/fabric-none/server/server.properties"), RunTarget.resolve(dir, null, activeRun, setOf(fabric.id), null)?.serverProperties)

        activeRun.parentFile.mkdirs()
        activeRun.writeText("${arclight.id}\n")
        val active = RunTarget.resolve(dir, null, activeRun, cells, legacy)
        assertEquals(dir.resolve("run/arclight-fabric-none/server/server.properties"), active?.serverProperties)
        assertEquals(RunFolders.rconPort(arclight), active?.defaultRconPort)
        assertTrue(active?.description.orEmpty().contains("Arclight Fabric, None"))

        assertEquals(dir.resolve("run/fabric-none/server/server.properties"), RunTarget.resolve(dir, fabric.id, activeRun, cells, legacy)?.serverProperties)
        val unknown = assertThrows(GradleException::class.java) { RunTarget.resolve(dir, "neoforge-none", activeRun, cells, legacy) }
        assertEquals("The cell neoforge-none is not selected. The selected cells are fabric-none, arclight-fabric-none.", unknown.message)
    }

    private companion object {
        const val MINECRAFT_PORT = 25565
        const val RCON_PORT = 25575
    }
}
