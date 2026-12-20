package de.waterdu.atlantis.addon.gradle.runs

/**
 * An integration of the addon run matrix: the mod or plugin that a cell installs next to Atlantis.
 *
 * @property id the part of a cell ID that names the integration
 * @property displayName the name of the integration in messages and run names
 */
enum class Integration(val id: String, val displayName: String) {

    /**
     * No integration, only Atlantis.
     */
    NONE("none", "None"),

    /**
     * Pixelmon, a NeoForge mod.
     */
    PIXELMON("pixelmon", "Pixelmon"),

    /**
     * Cobblemon, a NeoForge and Fabric mod.
     */
    COBBLEMON("cobblemon", "Cobblemon"),

    /**
     * Vault with EssentialsX, Bukkit plugins.
     */
    VAULT("vault", "Vault")
}
