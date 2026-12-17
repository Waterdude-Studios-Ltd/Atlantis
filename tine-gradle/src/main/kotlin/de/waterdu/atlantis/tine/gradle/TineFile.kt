package de.waterdu.atlantis.tine.gradle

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
 * Writes the Tine file `build/libs/<name>-<version>.tine`, a copy of the jar with the same bytes. A server owner puts
 * it in `mods/`: the loaders only read `*.jar` files there, so they do not see it, and Trident loads it.
 *
 * The jar stays the artifact of the build: dependency resolution, the Maven publication and other Tines that depend on
 * this Tine use the jar. The Tine Server run uses neither file: it loads the Tine from its class and resource folders,
 * so that hotswap and the file watcher see each compile without a new archive.
 */
abstract class TineFile : DefaultTask() {

    /**
     * The jar to copy.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jar: RegularFileProperty

    /**
     * The Tine file to write.
     */
    @get:OutputFile
    abstract val tineFile: RegularFileProperty

    /**
     * Copies the jar to the Tine file.
     */
    @TaskAction
    fun copy() {
        Files.copy(jar.get().asFile.toPath(), tineFile.get().asFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {

        const val TASK = "tineFile"
        const val EXTENSION = ".tine"

        /**
         * Registers the `tineFile` task, which copies the output of the `jar` task to the same folder with the
         * extension [EXTENSION]. If [enabled] is `true`, `assemble`, and so `build`, runs it too.
         *
         * @param project the Tine project, with the `java` plugin applied
         * @param enabled whether `assemble` writes the Tine file
         */
        fun configure(project: Project, enabled: Provider<Boolean>) = with(project) {
            val jarTask = tasks.named<Jar>("jar")
            val tineFile = tasks.register<TineFile>(TASK) {
                group = "tine"
                description = "Writes the Tine file, build/libs/<name>-<version>.tine, a copy of the jar for the mods folder of a server."
                jar.set(jarTask.flatMap { it.archiveFile })
                tineFile.set(jarTask.flatMap { task -> task.destinationDirectory.file(task.archiveFileName.map { it.removeSuffix(".jar") + EXTENSION }) })
            }

            tasks.named("assemble") {
                dependsOn(enabled.map { if (it) listOf(tineFile) else emptyList() })
            }
        }
    }
}
