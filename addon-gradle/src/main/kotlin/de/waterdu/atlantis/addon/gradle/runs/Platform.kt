package de.waterdu.atlantis.addon.gradle.runs

/**
 * A server platform of the addon run matrix.
 *
 * @property id the part of a cell ID that names the platform
 * @property displayName the name of the platform in messages and run names
 * @property isArclight whether the platform is an Arclight server, which also loads Bukkit plugins
 */
enum class Platform(val id: String, val displayName: String, val isArclight: Boolean) {

    /**
     * A NeoForge server.
     */
    NEOFORGE("neoforge", "NeoForge", false),

    /**
     * A Fabric server.
     */
    FABRIC("fabric", "Fabric", false),

    /**
     * An Arclight server on NeoForge.
     */
    ARCLIGHT_NEOFORGE("arclight-neoforge", "Arclight NeoForge", true),

    /**
     * An Arclight server on Fabric.
     */
    ARCLIGHT_FABRIC("arclight-fabric", "Arclight Fabric", true);

    /**
     * The mod loader of the platform, as the platform without Arclight: [NEOFORGE] or [FABRIC]. The client of a cell
     * and the mods that it installs are those of this loader.
     */
    val loader: Platform
        get() = when (this) {
            NEOFORGE, ARCLIGHT_NEOFORGE -> NEOFORGE
            FABRIC, ARCLIGHT_FABRIC -> FABRIC
        }
}
