package de.waterdu.atlantis.addon.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.bundling.Jar
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Writes the addon file `build/libs/<name>-<version>.addon`, a copy of the jar with the same bytes. A server owner puts
 * it in `mods/`: the loaders only read `*.jar` files there, so they do not see it, and Trident loads it.
 *
 * The jar stays the artifact of the build: dependency resolution, the Maven publication and other addons that depend on
 * this addon use the jar. The server runs of the cells use no addon file: they load the addon from its class and
 * resource folders, so that hotswap and the file watcher see each compile without a new archive, or, on intermediary
 * names, from its jar.
 */
abstract class AddonFile : DefaultTask() {

    /**
     * The jar to copy.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jar: RegularFileProperty

    /**
     * The addon file to write.
     */
    @get:OutputFile
    abstract val addonFile: RegularFileProperty

    /**
     * Copies the jar to the addon file.
     */
    @TaskAction
    fun copy() {
        Files.copy(jar.get().asFile.toPath(), addonFile.get().asFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {

        const val TASK = "addonFile"
        const val EXTENSION = ".addon"

        /**
         * Registers the `addonFile` task, which copies the output of the `jar` task to the same folder with the
         * extension [EXTENSION]. If [enabled] is `true`, `assemble`, and so `build`, runs it too.
         *
         * @param project the addon project, with the `java` plugin applied
         * @param enabled whether `assemble` writes the addon file
         */
        fun configure(project: Project, enabled: Provider<Boolean>) = with(project) {
            val jarTask = tasks.named<Jar>("jar")
            val addonFile = tasks.register<AddonFile>(TASK) {
                group = "addon"
                description = "Writes the addon file, build/libs/<name>-<version>.addon, a copy of the jar for the mods folder of a server."
                jar.set(jarTask.flatMap { it.archiveFile })
                addonFile.set(jarTask.flatMap { task -> task.destinationDirectory.file(task.archiveFileName.map { it.removeSuffix(".jar") + EXTENSION }) })
            }

            tasks.named("assemble") {
                dependsOn(enabled.map { if (it) listOf(addonFile) else emptyList() })
            }
        }
    }
}
