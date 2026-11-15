package de.waterdu.atlantis.tine.gradle.remote

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/**
 * Generates `<id>.json`, an update JSON in NeoForge's format, in [outputDirectory]. The task downloads the current
 * file from [url] (a missing file is an empty start), merges in this release with [UpdateJson.merge] and writes the
 * result. The task refuses to replace an entry for a version that the file already lists, unless [force] is `true`.
 *
 * All values are read when the task runs, so that the configuration cache stays valid.
 */
@UntrackedTask(because = "Reads the current update JSON from a web server")
abstract class GenerateUpdateJson : DefaultTask() {

    /**
     * The public URL of the update JSON. If it is not set, the task starts from an empty file.
     */
    @get:Input
    @get:Optional
    abstract val url: Property<String>

    /**
     * The mod ID, which names the file. If it is not set, the task reads it from [metadata].
     */
    @get:Input
    @get:Optional
    abstract val modId: Property<String>

    /**
     * A `tine.json` to read the mod ID and the fallback homepage (its `issues`) from.
     */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val metadata: RegularFileProperty

    /**
     * The version of the release.
     */
    @get:Input
    abstract val version: Property<String>

    /**
     * The homepage to write to the file. If it is not set, the task uses the `issues` of [metadata], or keeps the
     * homepage that the file already has.
     */
    @get:Input
    @get:Optional
    abstract val homepage: Property<String>

    /**
     * The changelog of the release. It takes priority over [changelogFile].
     */
    @get:Input
    @get:Optional
    abstract val changelog: Property<String>

    /**
     * A Markdown changelog. The task uses the section whose heading starts with [version].
     */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val changelogFile: RegularFileProperty

    /**
     * Whether the release becomes `<mc>-recommended`. `<mc>-latest` is always set.
     */
    @get:Input
    abstract val recommended: Property<Boolean>

    /**
     * The Minecraft versions that the release supports, each a key in the file.
     */
    @get:Input
    abstract val minecraft: ListProperty<String>

    /**
     * Whether to replace an entry for a version that the file already lists.
     */
    @get:Input
    abstract val force: Property<Boolean>

    /**
     * The directory to write `<id>.json` to. The task deletes all other files in it.
     */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /**
     * Downloads, merges and writes the update JSON.
     */
    @TaskAction
    fun generate() {
        val tine = metadata.orNull?.asFile?.let { JsonSlurper().parse(it) as? Map<*, *> }.orEmpty()
        val id = modId.orNull ?: tine["id"] as? String ?: throw GradleException("Set the mod ID of the update JSON")
        val release = UpdateRelease(
            version = version.get(),
            minecraft = minecraft.get(),
            changelog = changelog.orNull ?: readChangelog(),
            recommended = recommended.get(),
            homepage = homepage.orNull ?: tine["issues"] as? String
        )

        val source = url.orNull
        val existing = if (source == null) {
            logger.lifecycle("No update URL is set, the update JSON starts empty")
            emptyMap()
        } else {
            UpdateJson.parse(UpdateJson.fetch(source))
        }
        val merged = UpdateJson.merge(existing, release, force.get())

        val directory = outputDirectory.get().asFile
        directory.listFiles()?.forEach { it.deleteRecursively() }
        directory.mkdirs()
        val output = directory.resolve("$id.json")
        output.writeText(UpdateJson.write(merged))
        logger.lifecycle("Generated ${output.name} for ${release.version} (${release.minecraft.joinToString()}${if (release.recommended) ", recommended" else ""})")
    }

    /**
     * Reads the section of [changelogFile] for [version].
     *
     * @return the section, or an empty string if there is no file or no section for the version
     */
    private fun readChangelog(): String {
        val file = changelogFile.orNull?.asFile ?: return ""
        return UpdateJson.changelogSection(file.readText(), version.get()) ?: "".also {
            logger.warn("${file.name} has no section for ${version.get()}, the changelog is empty")
        }
    }
}
