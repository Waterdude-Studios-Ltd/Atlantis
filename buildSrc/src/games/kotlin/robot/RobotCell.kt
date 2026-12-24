package robot

import java.io.File

/**
 * What a robot cell adds to the games of its loader, with all that the runner must know of that mod.
 */
enum class Integration {

    /** Pixelmon on the server and the client. */
    PIXELMON {

        override val commands: List<String> = listOf("gamerule pixelmonSpawning false")

        /**
         * Turns off the screen that asks a new player for a starter Pokémon.
         *
         * @param dir the game folder
         */
        override fun prepareServer(dir: File) {
            File(dir, "config/pixelmon/config.yml").apply { parentFile.mkdirs() }.writeText("starter-on-join: false\n")
        }

        /**
         * Finds the error of Pixelmon 9.4.2 that ends some joins: the client reads the list of species on a network
         * thread, while the main thread changes it.
         *
         * @param console the console of the client
         * @return what happened, or `null` for any other reason
         */
        override fun knownJoinError(console: String): String? =
            "Pixelmon failed to read its own list of species (SyncSpeciesPacket)".takeIf { SPECIES_ERROR in console }
    };

    /** The console commands that the server gets after its start. */
    abstract val commands: List<String>

    /**
     * Writes the settings of the mod into the game folder of a server.
     *
     * @param dir the game folder
     */
    abstract fun prepareServer(dir: File)

    /**
     * Finds an error of the mod itself that can end a join, and that says nothing about Atlantis. Only such a join is
     * tried again.
     *
     * @param console the console of the client
     * @return what happened, or `null` for any other reason
     */
    abstract fun knownJoinError(console: String): String?

    private companion object {
        const val SPECIES_ERROR = "Failed to decode packet: com.pixelmonmod.pixelmon.comm.packetHandlers.sync.SyncSpeciesPacket"
    }
}

/**
 * A robot cell: the loader and the mods of a server and a client that play the scenarios with the tag of the cell.
 *
 * @property name the name, which is also the tag of its scenarios without the `@`
 * @property loader the loader of both sides, `neoforge` or `fabric`
 * @property integration the mod that the cell adds
 */
data class RobotCell(val name: String, val loader: String, val integration: Integration) {

    /** The tag of the scenarios that the cell plays. */
    val tag: String
        get() = "@$name"

    companion object {

        /** All cells. */
        val ALL: List<RobotCell> = listOf(RobotCell("neoforge-pixelmon", "neoforge", Integration.PIXELMON))

        /**
         * Reads a comma-separated list of cell names.
         *
         * @param list the names, or a blank text for all cells
         * @return the named cells in the order given
         * @throws IllegalArgumentException if a name is not a cell, or if the list holds only commas and spaces
         */
        fun parse(list: String): List<RobotCell> {
            if (list.isBlank()) {
                return ALL
            }

            val names = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            require(names.isNotEmpty()) { "The cell list '$list' names no cell. Valid cells: ${validNames()}" }

            return names.map { name -> requireNotNull(ALL.firstOrNull { it.name == name }) { "Unknown robot cell '$name'. Valid cells: ${validNames()}" } }
        }

        /**
         * Lists the names of all cells for an error message.
         *
         * @return the names, separated by commas
         */
        private fun validNames(): String = ALL.joinToString(", ") { it.name }
    }
}
