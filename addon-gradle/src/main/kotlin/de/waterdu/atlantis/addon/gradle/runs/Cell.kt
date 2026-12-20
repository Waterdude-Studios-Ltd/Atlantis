package de.waterdu.atlantis.addon.gradle.runs

/**
 * A cell of the addon run matrix: a platform with one integration. Each valid cell has its own server run and a
 * matching client run.
 *
 * @property platform the server platform
 * @property integration the integration that the cell installs
 */
data class Cell(val platform: Platform, val integration: Integration) {

    /**
     * The ID of the cell, for example `neoforge-pixelmon`. Run folders use it.
     */
    val id: String
        get() = "${platform.id}-${integration.id}"

    /**
     * The name of the cell in run names, for example `NeoForge, Pixelmon`.
     */
    val displayName: String
        get() = "${platform.displayName}, ${integration.displayName}"

    /**
     * The suffix of the task names of the cell, for example `NeoforgePixelmon`.
     */
    val taskSuffix: String
        get() = id.split('-').joinToString("") { part -> part.replaceFirstChar(Char::uppercaseChar) }

    /**
     * The cell whose client joins the server of this cell: the loader of the platform without Arclight, with the same
     * integration. Vault has no client part, so a Vault cell uses the client with no integration. Cells with the same
     * client share its run and its game folder.
     */
    val client: Cell
        get() = Cell(platform.loader, if (integration == Integration.VAULT) Integration.NONE else integration)

    /**
     * Whether the server of the cell runs on intermediary names and so loads the addon as its jar, not from its output
     * folders. Atlantis remaps only jar addons. Arclight Fabric servers and the Fabric production runs of Cobblemon
     * do this, so their `addonReload` builds the jar first.
     */
    val loadsAddonJar: Boolean
        get() = platform == Platform.ARCLIGHT_FABRIC || (platform == Platform.FABRIC && integration == Integration.COBBLEMON)

    /**
     * Gives the reason why the cell cannot run.
     *
     * @return the message that names the cell and the reason, or `null` if the cell can run
     */
    fun refusal(): String? {
        val reason = when {
            integration == Integration.PIXELMON && platform.loader == Platform.FABRIC -> "Pixelmon has no Fabric build"
            integration == Integration.VAULT && !platform.isArclight -> "Vault is a Bukkit plugin, which only Arclight loads"
            else -> return null
        }
        return "$reason, so the cell ${platform.displayName} × ${integration.displayName} cannot run."
    }

    /**
     * Gives the ID of the cell.
     *
     * @return [id]
     */
    override fun toString(): String = id

    companion object {

        /**
         * The cell that an addon gets when it selects none: Fabric with no integration.
         */
        val DEFAULT: Cell = Cell(Platform.FABRIC, Integration.NONE)

        /**
         * Gives every cell that can run.
         *
         * @return the cells, in the order of the platforms and then of the integrations
         */
        fun valid(): List<Cell> = Platform.entries.flatMap { platform -> Integration.entries.map { Cell(platform, it) } }
            .filter { it.refusal() == null }

        /**
         * Finds a valid cell by its ID.
         *
         * @param id the ID, for example `neoforge-pixelmon`
         * @return the cell, or `null` if no valid cell has the ID
         */
        fun fromId(id: String): Cell? = valid().firstOrNull { it.id == id }
    }
}
