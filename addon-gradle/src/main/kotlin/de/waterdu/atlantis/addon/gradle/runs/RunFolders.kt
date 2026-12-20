package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.GradleException
import java.io.File
import java.util.Properties

/**
 * The game folders and ports of the cells. Each cell has its own server folder `run/<cell>/server` in the addon project,
 * so that the worlds and configs of cells never mix, and its own ports, so that two cells can run at once.
 *
 * The ports follow one formula. The server port is `25600 + 10 × p + 2 × i`, where `p` is the position of the platform
 * in [Platform] (0 to 3) and `i` is the position of the integration in [Integration] (0 to 3). The RCON port is the
 * server port plus 1. So the ports are 25600 to 25637, each cell has two of its own, and no cell uses Minecraft's
 * default ports 25565 and 25575, which a server that the author starts by hand uses.
 */
object RunFolders {

    /**
     * The folder of the game folders, relative to the addon project.
     */
    const val ROOT = "run"

    /**
     * The file that names the active cell, relative to the build folder. The prepare task of a cell writes its ID.
     */
    const val ACTIVE_RUN = "addon/active-run"

    /**
     * The name of the server properties file in a server folder.
     */
    const val SERVER_PROPERTIES = "server.properties"

    /**
     * Gives the server folder of a cell.
     *
     * @param cell the cell
     * @return the folder, relative to the addon project, for example `run/neoforge-pixelmon/server`
     */
    fun server(cell: Cell): String = "$ROOT/${cell.id}/server"

    /**
     * Gives the client folder of a cell. It is the folder of the cell's [Cell.client], so cells with the same client
     * share it: Arclight NeoForge × Pixelmon uses `run/neoforge-pixelmon/client`.
     *
     * @param cell the cell
     * @return the folder, relative to the addon project
     */
    fun client(cell: Cell): String = "$ROOT/${cell.client.id}/client"

    /**
     * Gives the server port of a cell, `25600 + 10 × p + 2 × i`.
     *
     * @param cell the cell
     * @return the port
     */
    fun serverPort(cell: Cell): Int = BASE_PORT + PLATFORM_STEP * cell.platform.ordinal + INTEGRATION_STEP * cell.integration.ordinal

    /**
     * Gives the RCON port of a cell, the server port plus 1.
     *
     * @param cell the cell
     * @return the port
     */
    fun rconPort(cell: Cell): Int = serverPort(cell) + 1

    private const val BASE_PORT = 25600
    private const val PLATFORM_STEP = 10
    private const val INTEGRATION_STEP = 2
}

/**
 * The server that `addonReload` and `addonStop` talk to.
 *
 * @property description the server in messages, for example `the server of the cell NeoForge, Pixelmon`
 * @property serverProperties the `server.properties` of the server, which gives its RCON port and password
 * @property defaultRconPort the RCON port to use if the file does not give one
 */
data class RunTarget(val description: String, val serverProperties: File, val defaultRconPort: Int) {

    /**
     * Reads the RCON settings of the server from [serverProperties].
     *
     * @return the settings, or `null` if the file does not exist, RCON is off, or it has no password
     */
    fun rcon(): RconSettings? {
        if (!serverProperties.isFile) {
            return null
        }

        val properties = Properties()
        serverProperties.reader().use(properties::load)
        val password = properties.getProperty(RCON_PASSWORD)?.takeIf { it.isNotBlank() && properties.getProperty(ENABLE_RCON)?.trim() == "true" } ?: return null
        val port = properties.getProperty(RCON_PORT)?.trim()?.toIntOrNull() ?: defaultRconPort
        return RconSettings(port, password)
    }

    /**
     * The RCON settings of a server.
     *
     * @property port the RCON port
     * @property password the RCON password
     */
    data class RconSettings(val port: Int, val password: String)

    companion object {

        /**
         * The key of the server property that turns RCON on.
         */
        const val ENABLE_RCON = "enable-rcon"

        /**
         * The key of the server property that sets the RCON port.
         */
        const val RCON_PORT = "rcon.port"

        /**
         * The key of the server property that sets the RCON password.
         */
        const val RCON_PASSWORD = "rcon.password"

        /**
         * The RCON port of Minecraft, which the addon Server run of the plugin before cells uses.
         */
        const val DEFAULT_RCON_PORT = 25575

        /**
         * Finds the server to talk to. The order is: the cell named with `--cell`, the active cell that the last prepare
         * recorded, the addon Server run of the plugin before cells if its `server.properties` exists, and the only
         * selected cell.
         *
         * @param projectDir the folder of the addon project
         * @param requested the ID of the cell named with `--cell`, or `null`
         * @param activeRun the file that names the active cell
         * @param cells the IDs of the selected cells
         * @param legacy the `server.properties` of the addon Server run before cells, or `null` if the build has none
         * @return the server, or `null` if none is active and the build selects more than one cell
         * @throws GradleException if [requested] is not a selected cell
         */
        fun resolve(projectDir: File, requested: String?, activeRun: File, cells: Set<String>, legacy: File?): RunTarget? {
            if (requested != null) {
                if (requested !in cells) {
                    throw GradleException("The cell $requested is not selected. The selected cells are ${cells.joinToString()}.")
                }

                return of(projectDir, requested)
            }

            val active = if (activeRun.isFile) activeRun.readText().trim() else null
            return when {
                active != null && active in cells -> of(projectDir, active)
                legacy != null && legacy.isFile -> RunTarget("the addon Server run", legacy, DEFAULT_RCON_PORT)
                cells.size == 1 -> of(projectDir, cells.single())
                else -> null
            }
        }

        /**
         * Gives the server of a cell.
         *
         * @param projectDir the folder of the addon project
         * @param id the ID of the cell
         * @return the server
         * @throws GradleException if no valid cell has the ID
         */
        private fun of(projectDir: File, id: String): RunTarget {
            val cell = Cell.fromId(id) ?: throw GradleException("No cell has the ID $id.")
            return RunTarget(
                "the server of the cell ${cell.displayName}",
                projectDir.resolve(RunFolders.server(cell)).resolve(RunFolders.SERVER_PROPERTIES),
                RunFolders.rconPort(cell)
            )
        }
    }
}
