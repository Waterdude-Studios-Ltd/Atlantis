package de.waterdu.atlantis.addon.gradle.runs

/**
 * The consumable configuration of an addon project that holds the output folders of the `client` source set and the
 * folder of the list of client classes. The client runs of the hidden NeoForge run project ([NeoForgeRunsPlugin])
 * resolve it by its usage, so that they load the client part of the addon from its folders.
 */
object AddonClientElements {

    /**
     * The name of the configuration.
     */
    const val NAME = "addonClientElements"

    /**
     * The value of the `org.gradle.usage` attribute of the configuration. No Java configuration accepts it, so only a
     * request for this value selects the configuration.
     */
    const val USAGE = "atlantis-addon-client"
}
