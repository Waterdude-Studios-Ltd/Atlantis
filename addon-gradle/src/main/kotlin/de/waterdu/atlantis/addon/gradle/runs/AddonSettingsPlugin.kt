package de.waterdu.atlantis.addon.gradle.runs

import de.waterdu.atlantis.addon.gradle.AddonVersions
import org.gradle.api.IsolatedAction
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.initialization.Settings

/**
 * The settings plugin `de.waterdu.atlantis.addon.settings`. It adds the `addonRuns { }` extension, where an addon
 * selects the cells of the run matrix, and makes the selection available to the projects of the build through
 * [AddonRunsExtension.find].
 *
 * When a selected cell runs NeoForge, as its server or as its client, the plugin includes the hidden project
 * `:addon-runs-neoforge` in `.gradle/addon-runs/neoforge` and applies [NeoForgeRunsPlugin] to it. Otherwise it adds no
 * project, so a Fabric-only addon has no NeoForge setup.
 *
 * With this plugin applied, the build script of the addon must apply `de.waterdu.atlantis.addon` without a version,
 * because the plugin is already on the class path. Gradle refuses a version there.
 */
class AddonSettingsPlugin : Plugin<Settings> {

    /**
     * Applies the plugin to the settings of an addon build.
     *
     * @param settings the settings
     */
    override fun apply(settings: Settings) {
        val property = { name: String -> settings.providers.gradleProperty(name).orNull }
        val runs = AddonRunsExtension(AddonVersions.load(property), RunNetwork.load(property))
        settings.extensions.add(AddonRunsExtension::class.java, AddonRunsExtension.NAME, runs)
        settings.gradle.extensions.add(AddonRunsExtension::class.java, AddonRunsExtension.NAME, runs)
        settings.gradle.settingsEvaluated {
            runs.lock()
            if (runs.needsNeoForge) {
                includeNeoForgeRuns(this)
            }
        }
    }

    /**
     * Includes the hidden NeoForge run project. Gradle refuses a project folder that does not exist, so the plugin
     * makes the folder first.
     *
     * @param settings the settings
     */
    private fun includeNeoForgeRuns(settings: Settings) {
        val dir = settings.rootDir.resolve(NEOFORGE_RUNS_DIR)
        dir.mkdirs()
        settings.include(NEOFORGE_RUNS_PATH)
        settings.project(NEOFORGE_RUNS_PATH).projectDir = dir
        settings.gradle.lifecycle.beforeProject(ApplyNeoForgeRuns())
    }

    /**
     * Applies [NeoForgeRunsPlugin] to the hidden NeoForge run project, before Gradle evaluates it. The project has no
     * build script of its own.
     */
    private class ApplyNeoForgeRuns : IsolatedAction<Project> {

        /**
         * Applies the plugin if the project is the hidden NeoForge run project.
         *
         * @param project the project that Gradle evaluates next
         */
        override fun execute(project: Project) {
            if (project.path == NEOFORGE_RUNS_PATH) {
                project.pluginManager.apply(NeoForgeRunsPlugin::class.java)
            }
        }
    }

    companion object {

        /**
         * The path of the hidden NeoForge run project.
         */
        const val NEOFORGE_RUNS_PATH = ":addon-runs-neoforge"

        /**
         * The folder of the hidden NeoForge run project, relative to the root of the build.
         */
        const val NEOFORGE_RUNS_DIR = ".gradle/addon-runs/neoforge"
    }
}
