package joincheck

import org.gradle.api.GradleException

/**
 * One side of a join check cell.
 *
 * [SINGLE] is the server side of a cell that runs one process: the client joins its own integrated server.
 */
enum class Side {
    NEOFORGE,
    FABRIC,
    VANILLA,
    SINGLE,
}

/**
 * A join check cell: which client joins which server.
 *
 * @property name the name of the cell, client first and server second
 * @property client the side of the client
 * @property server the side of the server
 * @property reconfigure whether the check reconfigures the connection after the join
 * @property crash whether the check kills each process after the first server verdict, then starts them again in the same
 *     game folders. A single-player cell then opens the world of the first run from the disk.
 */
data class JoinCell(val name: String, val client: Side, val server: Side, val reconfigure: Boolean, val crash: Boolean = false) {

    /**
     * The verdict files that the cell waits for: `server`, `client`, or both. A vanilla peer runs no check addon, so
     * it writes no verdict. A single process writes both.
     */
    val expectedVerdicts: Set<String>
        get() {
            if (server == Side.SINGLE) {
                return linkedSetOf("server", "client")
            }

            val verdicts = linkedSetOf<String>()
            if (server != Side.VANILLA) {
                verdicts += "server"
            }
            if (client != Side.VANILLA) {
                verdicts += "client"
            }
            return verdicts
        }

    companion object {

        /** The 16 cells, grouped by kind. */
        val ALL: List<JoinCell> = listOf(
            JoinCell("neoforge-neoforge", Side.NEOFORGE, Side.NEOFORGE, false),
            JoinCell("fabric-fabric", Side.FABRIC, Side.FABRIC, false),
            JoinCell("fabric-neoforge", Side.FABRIC, Side.NEOFORGE, false),
            JoinCell("neoforge-fabric", Side.NEOFORGE, Side.FABRIC, false),
            JoinCell("vanilla-neoforge", Side.VANILLA, Side.NEOFORGE, false),
            JoinCell("vanilla-fabric", Side.VANILLA, Side.FABRIC, false),
            JoinCell("neoforge-vanilla", Side.NEOFORGE, Side.VANILLA, false),
            JoinCell("fabric-vanilla", Side.FABRIC, Side.VANILLA, false),
            JoinCell("neoforge-single", Side.NEOFORGE, Side.SINGLE, false),
            JoinCell("fabric-single", Side.FABRIC, Side.SINGLE, false),
            JoinCell("neoforge-reconfigure", Side.NEOFORGE, Side.NEOFORGE, true),
            JoinCell("fabric-reconfigure", Side.FABRIC, Side.FABRIC, true),
            JoinCell("neoforge-crash", Side.NEOFORGE, Side.NEOFORGE, false, crash = true),
            JoinCell("fabric-crash", Side.FABRIC, Side.FABRIC, false, crash = true),
            JoinCell("neoforge-reopen", Side.NEOFORGE, Side.SINGLE, true, crash = true),
            JoinCell("fabric-reopen", Side.FABRIC, Side.SINGLE, true, crash = true),
        )

        /**
         * Reads a comma-separated list of cell names.
         *
         * @param list the names, or `null` or a blank text for all cells
         * @return the named cells in the order given
         * @throws GradleException if a name is not a cell, or if the list holds only commas and spaces
         */
        fun parse(list: String?): List<JoinCell> {
            if (list.isNullOrBlank()) {
                return ALL
            }

            val names = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (names.isEmpty()) {
                throw GradleException("The cell list '$list' names no cell. Valid cells: ${validNames()}")
            }

            return names.map { name -> ALL.firstOrNull { it.name == name } ?: throw GradleException("Unknown join check cell '$name'. Valid cells: ${validNames()}") }
        }

        /**
         * Lists the names of all cells for an error message.
         *
         * @return the names, separated by commas
         */
        private fun validNames(): String = ALL.joinToString(", ") { it.name }
    }
}
