package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.permissions.registerPermissionManifest
import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * The `de.waterdu.atlantis.permissions` plugin. It writes the permission manifest of the main classes with
 * `generatePermissionManifest`, so that Atlantis registers the permission nodes of the mod. Apply it to any mod that
 * checks permissions through Atlantis. The addon plugin applies it.
 */
class PermissionsPlugin : Plugin<Project> {

    /**
     * Applies the `java` plugin and registers the manifest task for the main source set.
     *
     * @param project the project to apply the plugin to
     */
    override fun apply(project: Project) {
        project.pluginManager.apply("java")
        project.registerPermissionManifest()
    }
}
