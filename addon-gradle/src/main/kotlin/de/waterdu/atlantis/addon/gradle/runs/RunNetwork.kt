package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.GradleException
import java.io.Serializable

/**
 * The ports of the cells and the address that their servers bind to. Each cell has its own ports, so that two cells can
 * run at once.
 *
 * The ports follow one formula. The server port is `basePort + 10 × p + 2 × i`, where `p` is the position of the platform
 * in [Platform] (0 to 3) and `i` is the position of the integration in [Integration] (0 to 3). The RCON port is the
 * server port plus 1. With the default base 25600, the ports are 25600 to 25637, and no cell uses Minecraft's default
 * ports 25565 and 25575, which a server that the author starts by hand uses.
 *
 * The Gradle property [BASE_PORT_PROPERTY] sets the base, so that two addon projects can run the same cell at once. The
 * Gradle property [SERVER_IP_PROPERTY] sets the `server-ip` of the servers. Minecraft binds RCON to the same address, so
 * RCON is on the loopback address only while the servers are.
 *
 * @property basePort the port of the first cell, NeoForge × None
 * @property serverIp the `server-ip` of the servers, or an empty string to bind all addresses
 */
data class RunNetwork(val basePort: Int, val serverIp: String) : Serializable {

    /**
     * The address that the clients join and that `addonReload` and `addonStop` send RCON commands to: [serverIp], or
     * the loopback address if the servers bind all addresses.
     */
    val clientHost: String
        get() = hostOf(serverIp)

    /**
     * Gives the address of the server of a cell for a quick play of its client, `host:port`. An IPv6 address is in
     * brackets, because Minecraft takes the text after the first colon as the port otherwise.
     *
     * @param cell the cell
     * @return the address, such as `127.0.0.1:25610` or `[fd00::1]:25610`
     */
    fun quickPlayAddress(cell: Cell): String {
        val host = if (':' in clientHost && !clientHost.startsWith('[')) "[$clientHost]" else clientHost
        return "$host:${serverPort(cell)}"
    }

    /**
     * Gives the server port of a cell, `basePort + 10 × p + 2 × i`.
     *
     * @param cell the cell
     * @return the port
     */
    fun serverPort(cell: Cell): Int = basePort + PLATFORM_STEP * cell.platform.ordinal + INTEGRATION_STEP * cell.integration.ordinal

    /**
     * Gives the RCON port of a cell, the server port plus 1.
     *
     * @param cell the cell
     * @return the port
     */
    fun rconPort(cell: Cell): Int = serverPort(cell) + 1

    companion object {

        /**
         * The Gradle property that sets [basePort].
         */
        const val BASE_PORT_PROPERTY = "addon.runs.basePort"

        /**
         * The Gradle property that sets [serverIp].
         */
        const val SERVER_IP_PROPERTY = "addon.runs.serverIp"

        /**
         * The IPv4 loopback address. The runs use it, not `localhost`, because `localhost` can resolve to the IPv6
         * address `::1`, and Minecraft listens only on IPv4.
         */
        const val LOOPBACK = "127.0.0.1"

        /**
         * The default of [basePort].
         */
        const val DEFAULT_BASE_PORT = 25600

        /**
         * The settings without Gradle properties: base port 25600 on the loopback address.
         */
        val DEFAULT: RunNetwork = RunNetwork(DEFAULT_BASE_PORT, LOOPBACK)

        /**
         * Reads the settings from the Gradle properties [BASE_PORT_PROPERTY] and [SERVER_IP_PROPERTY].
         *
         * @param property the lookup of a Gradle property by name, which gives `null` if the property is not set
         * @return the settings
         * @throws GradleException if the base port is not a number from 1024 to 65498
         */
        fun load(property: (String) -> String?): RunNetwork {
            val base = property(BASE_PORT_PROPERTY)?.trim()?.let { value ->
                value.toIntOrNull()?.takeIf { it in MIN_BASE_PORT..MAX_BASE_PORT }
                    ?: throw GradleException("The Gradle property $BASE_PORT_PROPERTY is $value. It must be a number from $MIN_BASE_PORT to $MAX_BASE_PORT.")
            } ?: DEFAULT_BASE_PORT
            return RunNetwork(base, property(SERVER_IP_PROPERTY)?.trim() ?: LOOPBACK)
        }

        /**
         * Gives the address to connect to for a server that binds an address.
         *
         * @param serverIp the `server-ip` of the server, or an empty string
         * @return [serverIp], or [LOOPBACK] if the server binds all addresses
         */
        fun hostOf(serverIp: String): String = if (serverIp.isBlank() || serverIp.trim() in ANY_ADDRESS) LOOPBACK else serverIp.trim()

        private const val PLATFORM_STEP = 10
        private const val INTEGRATION_STEP = 2
        private const val MIN_BASE_PORT = 1024
        private const val MAX_BASE_PORT = 65535 - PLATFORM_STEP * 3 - INTEGRATION_STEP * 3 - 1
        private val ANY_ADDRESS = setOf("0.0.0.0", "::", "[::]")
    }
}
