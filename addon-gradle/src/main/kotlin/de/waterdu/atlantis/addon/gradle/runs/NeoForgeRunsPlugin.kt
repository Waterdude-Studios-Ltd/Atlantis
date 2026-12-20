package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import net.neoforged.moddevgradle.dsl.NeoForgeExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Sets up the hidden NeoForge run project `:addon-runs-neoforge` with ModDevGradle and the NeoForge version of the
 * addon. [AddonSettingsPlugin] applies it only when a selected cell runs NeoForge.
 */
class NeoForgeRunsPlugin : Plugin<Project> {

    /**
     * Applies the plugin to the hidden NeoForge run project.
     *
     * @param project the hidden project
     */
    override fun apply(project: Project) {
        val versions = AddonVersions.load { project.findProperty(it)?.toString() }
        project.pluginManager.apply(MODDEV_PLUGIN)
        project.extensions.configure(NeoForgeExtension::class.java) {
            version = versions.neoforge
        }
    }

    private companion object {
        const val MODDEV_PLUGIN = "net.neoforged.moddev"
    }
}
