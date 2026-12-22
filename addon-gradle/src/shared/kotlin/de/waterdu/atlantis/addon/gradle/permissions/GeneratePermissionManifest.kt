package de.waterdu.atlantis.addon.gradle.permissions

import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.language.jvm.tasks.ProcessResources

/**
 * Scans the compiled classes with [PermissionScanner] and writes the permission manifest,
 * `META-INF/atlantis/permissions.json`, to [outputDirectory]. Atlantis reads the manifest of each mod and addon when it
 * starts, and registers the nodes where the platform needs it. The task fails if a node is not valid, if two sites give
 * one node different defaults, or if a `@DynamicPermissions` method has a wrong signature. Sites whose node is not a
 * constant are listed at the info log level.
 */
@CacheableTask
abstract class GeneratePermissionManifest : DefaultTask() {

    /**
     * The folders of the compiled classes to scan.
     */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: ConfigurableFileCollection

    /**
     * The folder that gets `META-INF/atlantis/permissions.json`. [registerPermissionManifest] copies it into the
     * resources of the source set, so that it is in the jar and in the mod of runs.
     */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /**
     * Scans the classes and writes the manifest.
     */
    @TaskAction
    fun generate() {
        val scanner = PermissionScanner()
        classes.asFileTree.matching { include("**/*.class") }.visit {
            if (!isDirectory) {
                scanner.scan(file.readBytes(), path)
            }
        }

        val result = scanner.result()
        if (result.errors.isNotEmpty()) {
            throw GradleException("The permission checks are not valid:\n" + result.errors.joinToString("\n") { "  - $it" })
        }

        if (result.dynamic.isNotEmpty()) {
            logger.lifecycle("$path: ${result.dynamic.size} permission check(s) use a node that is not a constant. Add these nodes with a @DynamicPermissions method so that they are registered. Run with --info to see them.")
            result.dynamic.forEach { logger.info("  - $it") }
        }

        val manifest = linkedMapOf(
            "format" to FORMAT,
            "nodes" to result.nodes.map { linkedMapOf("node" to it.node, "default" to it.fallback, "sites" to it.sites.toList()) },
            "providers" to result.providers.map { linkedMapOf("class" to it.className, "method" to it.method, "default" to it.fallback) },
        )
        val file = outputDirectory.file(MANIFEST).get().asFile
        file.parentFile.mkdirs()
        file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(manifest)) + "\n")
    }

    companion object {

        /**
         * The path of the manifest in the jar.
         */
        const val MANIFEST = "META-INF/atlantis/permissions.json"

        /**
         * The version of the manifest format that Atlantis reads.
         */
        const val FORMAT = 1
    }
}

/**
 * Registers `generatePermissionManifest` for the source set and copies the manifest into the resources of the source
 * set with its `processResources` task, so that the manifest is in the jar, and in the mod of runs and tests on both
 * loaders. Fabric Loom only puts the classes and resources folders of a source set into the mod of a dev run.
 *
 * @param sourceSetName the name of the source set whose classes to scan
 * @return the task
 */
fun Project.registerPermissionManifest(sourceSetName: String = SourceSet.MAIN_SOURCE_SET_NAME): TaskProvider<GeneratePermissionManifest> {
    val sourceSet = extensions.getByType(SourceSetContainer::class.java).getByName(sourceSetName)
    val taskName = if (sourceSetName == SourceSet.MAIN_SOURCE_SET_NAME) "generatePermissionManifest" else "generate${sourceSetName.replaceFirstChar { it.uppercase() }}PermissionManifest"
    val task = tasks.register(taskName, GeneratePermissionManifest::class.java) {
        group = "atlantis"
        description = "Writes the permission manifest of the ${sourceSet.name} classes."
        classes.from(sourceSet.output.classesDirs)
        outputDirectory.set(layout.buildDirectory.dir("generated/atlantis-permissions/${sourceSet.name}"))
    }
    tasks.named(sourceSet.processResourcesTaskName, ProcessResources::class.java) { from(task) }
    return task
}
