package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.addon.gradle.lang.registerLangClass
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property

/**
 * The `de.waterdu.atlantis.lang` plugin. It writes the lang class of the main lang file,
 * `src/main/resources/META-INF/atlantis/lang.toml`, with `generateLangClass`, and compiles it with the main sources.
 * Apply it to any mod that has a lang file, and set the mod ID in `atlantisLang { modId = ... }`. Addons do not need
 * it, as the addon plugin registers the same task.
 */
class LangPlugin : Plugin<Project> {

    /**
     * Applies the `java` plugin, creates the `atlantisLang` extension and registers the task for the main source set.
     *
     * @param project the project to apply the plugin to
     */
    override fun apply(project: Project) {
        project.pluginManager.apply("java")
        val extension = project.extensions.create(EXTENSION, LangExtension::class.java)
        applyConventions(project, extension)
        project.registerLangClass(extension.modId, extension.packageName, extension.className)
    }

    companion object {

        /**
         * The name of the extension.
         */
        const val EXTENSION = "atlantisLang"

        /**
         * The default simple name of the lang class.
         */
        const val DEFAULT_CLASS_NAME = "Strings"

        /**
         * Sets the defaults of the package and the class name of the lang class.
         *
         * @param project the project of the lang class
         * @param extension the settings of the lang class
         */
        fun applyConventions(project: Project, extension: LangExtension) {
            extension.className.convention(DEFAULT_CLASS_NAME)
            extension.packageName.convention(project.provider { project.group.toString() })
        }
    }
}

/**
 * The settings of the lang class: the `atlantisLang { }` extension of the lang plugin, and the `addon { lang { } }`
 * block of the addon plugin.
 */
abstract class LangExtension {

    /**
     * The ID of the mod that owns the texts. The addon plugin sets it to the `id` of `addon.json`.
     */
    abstract val modId: Property<String>

    /**
     * The package of the lang class. Defaults to the group of the project.
     */
    abstract val packageName: Property<String>

    /**
     * The simple name of the lang class. Defaults to `Strings`.
     */
    abstract val className: Property<String>
}
