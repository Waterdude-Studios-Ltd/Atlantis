package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the game folders and ports of the cells, the Gradle properties of the ports and the server address, and how
 * `addonReload` and `addonStop` find their server.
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
        val network = RunNetwork.DEFAULT
        val ports = cells.flatMap { listOf(network.serverPort(it), network.rconPort(it)) }
        assertEquals(ports.size, ports.toSet().size, "no two cells share a port")
        assertFalse(MINECRAFT_PORT in ports, "no cell uses the default server port")
        assertFalse(RCON_PORT in ports, "no cell uses the default RCON port")

        assertEquals(25610, network.serverPort(Cell.DEFAULT))
        assertEquals(25611, network.rconPort(Cell.DEFAULT))
        assertEquals(25602, network.serverPort(Cell(Platform.NEOFORGE, Integration.PIXELMON)))
        assertEquals(25626, network.serverPort(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.VAULT)))

        assertEquals("run/neoforge-pixelmon/client", RunFolders.client(Cell(Platform.NEOFORGE, Integration.PIXELMON)))
        assertEquals("run/neoforge-pixelmon/client", RunFolders.client(Cell(Platform.ARCLIGHT_NEOFORGE, Integration.PIXELMON)))
        assertEquals("run/fabric-none/client", RunFolders.client(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)))
        assertEquals("run/fabric-cobblemon/client", RunFolders.client(Cell(Platform.ARCLIGHT_FABRIC, Integration.COBBLEMON)))
    }

    /**
     * Checks that `addon.runs.basePort` moves the ports of every cell, that `addon.runs.serverIp` sets the address of the
     * servers, that the clients join the loopback address when the servers bind all addresses, and that a base port out
     * of range fails with the name of the property.
     */
    @Test
    fun theGradlePropertiesSetThePortsAndTheAddress() {
        assertEquals(RunNetwork.DEFAULT, RunNetwork.load { null })
        assertEquals("127.0.0.1", RunNetwork.DEFAULT.clientHost)

        val moved = RunNetwork.load(mapOf("addon.runs.basePort" to "26000", "addon.runs.serverIp" to "")::get)
        assertEquals(26010, moved.serverPort(Cell.DEFAULT))
        assertEquals(26037, moved.rconPort(Cell(Platform.ARCLIGHT_FABRIC, Integration.VAULT)))
        assertEquals("", moved.serverIp, "an empty address binds all addresses")
        assertEquals("127.0.0.1", moved.clientHost, "the clients join the loopback address")

        val lan = RunNetwork.load(mapOf("addon.runs.serverIp" to "192.168.0.5")::get)
        assertEquals("192.168.0.5", lan.clientHost, "the clients join the address that the servers bind")
        assertEquals("127.0.0.1", RunNetwork.hostOf("0.0.0.0"))
        assertEquals("192.168.0.5:25610", lan.quickPlayAddress(Cell.DEFAULT))

        listOf("fd00::1", "[fd00::1]").forEach { address ->
            val ipv6 = RunNetwork.load(mapOf("addon.runs.serverIp" to address)::get)
            assertEquals("[fd00::1]:25610", ipv6.quickPlayAddress(Cell.DEFAULT), "Minecraft needs an IPv6 address in brackets")
        }

        listOf("80", "65499", "port").forEach { value ->
            val failure = assertThrows(GradleException::class.java) { RunNetwork.load(mapOf("addon.runs.basePort" to value)::get) }
            assertEquals("The Gradle property addon.runs.basePort is $value. It must be a number from 1024 to 65498.", failure.message)
        }
    }

    /**
     * Checks that RCON is reached on the `server-ip` of the server, because Minecraft binds RCON to it, and on the
     * loopback address when the server binds all addresses.
     */
    @Test
    fun rconIsOnTheAddressOfTheServer(@TempDir dir: File) {
        val properties = dir.resolve("server.properties")
        val target = RunTarget("the server", properties, 25611)

        properties.writeText("server-ip=192.168.0.5\nenable-rcon=true\nrcon.port=26011\nrcon.password=secret\n")
        assertEquals(RunTarget.RconSettings("192.168.0.5", 26011, "secret"), target.rcon())

        properties.writeText("server-ip=\nenable-rcon=true\nrcon.password=secret\n")
        assertEquals(RunTarget.RconSettings("127.0.0.1", 25611, "secret"), target.rcon())
    }

    /**
     * Checks that a named cell wins over the active run, that a single selected cell needs neither, and that several
     * selected cells with none active fail with a message that names `--cell` and the cells. The server run of the
     * plugin before cells is never a target.
     */
    @Test
    fun theTargetIsTheNamedCellThenTheActiveRun(@TempDir dir: File) {
        val fabric = Cell.DEFAULT
        val arclight = Cell(Platform.ARCLIGHT_FABRIC, Integration.NONE)
        val cells = setOf(fabric.id, arclight.id)
        val activeRun = dir.resolve("build/addon/active-run")
        val legacy = dir.resolve("run/server/server.properties")
        legacy.parentFile.mkdirs()
        legacy.writeText("enable-rcon=true\n")

        val noneActive = assertThrows(GradleException::class.java) { RunTarget.resolve(dir, null, activeRun, cells, BASE) }
        assertEquals("No cell is active, and several are selected. Name one with --cell: fabric-none, arclight-fabric-none.", noneActive.message)
        assertEquals(dir.resolve("run/fabric-none/server/server.properties"), RunTarget.resolve(dir, null, activeRun, setOf(fabric.id), BASE).serverProperties)

        activeRun.parentFile.mkdirs()
        activeRun.writeText("${arclight.id}\n")
        val active = RunTarget.resolve(dir, null, activeRun, cells, BASE)
        assertEquals(dir.resolve("run/arclight-fabric-none/server/server.properties"), active.serverProperties)
        assertEquals(RunNetwork.DEFAULT.rconPort(arclight), active.defaultRconPort)
        assertEquals(26031, RunTarget.resolve(dir, null, activeRun, cells, 26000).defaultRconPort, "the base port moves the RCON port")
        assertTrue(active.description.contains("Arclight Fabric, None"))

        assertEquals(dir.resolve("run/fabric-none/server/server.properties"), RunTarget.resolve(dir, fabric.id, activeRun, cells, BASE).serverProperties)
        val unknown = assertThrows(GradleException::class.java) { RunTarget.resolve(dir, "neoforge-none", activeRun, cells, BASE) }
        assertEquals("The cell neoforge-none is not selected. The selected cells are fabric-none, arclight-fabric-none.", unknown.message)
    }

    private companion object {
        const val MINECRAFT_PORT = 25565
        const val RCON_PORT = 25575
        const val BASE = RunNetwork.DEFAULT_BASE_PORT
    }
}
