package de.waterdu.atlantis.addon.gradle.remote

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

import java.net.URI

/**
 * Generates `<id>.json`, an update JSON in NeoForge's format, in [outputDirectory]. The task downloads the current
 * file from [url], merges in this release with [UpdateJson.merge] and writes the result, next to a
 * `<id>.json.source` file with the SHA-1 of what it downloaded, so that [UploadUpdateJson] can check that the remote
 * file did not change since. The task refuses to replace an entry for a version that the file already lists, unless
 * [force] is `true`.
 *
 * An unset [url], a URL whose file name is not `<id>.json`, and a file that does not exist (404) fail the task, because
 * the upload would then replace the remote file with one that lists only this release. Set [newFile] to start a new
 * file anyway.
 *
 * All values are read when the task runs, so that the configuration cache stays valid.
 */
@UntrackedTask(because = "Reads the current update JSON from a web server")
abstract class GenerateUpdateJson : DefaultTask() {

    /**
     * The public URL of the update JSON. Its file name must be `<id>.json`, the name that the upload writes.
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
     * An `addon.json` to read the mod ID and the fallback homepage (its `issues`) from.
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
     * Whether to start a new file when [url] is not set or the file does not exist yet. Defaults to `false`.
     */
    @get:Input
    abstract val newFile: Property<Boolean>

    init {
        newFile.convention(false)
    }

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
        val addon = metadata.orNull?.asFile?.let { JsonSlurper().parse(it) as? Map<*, *> }.orEmpty()
        val id = modId.orNull ?: addon["id"] as? String ?: throw GradleException("Set the mod ID of the update JSON")
        val release = UpdateRelease(
            version = version.get(),
            minecraft = minecraft.get(),
            changelog = changelog.orNull ?: readChangelog(),
            recommended = recommended.get(),
            homepage = homepage.orNull ?: addon["issues"] as? String
        )

        val source = url.orNull
        val fetched = if (source == null) {
            if (!newFile.get()) {
                throw GradleException("No update URL is set. Set it, or pass -PnewUpdateJson to start a new update JSON")
            }

            logger.lifecycle("No update URL is set, the update JSON starts empty")
            null
        } else {
            val name = URI(source).path.substringAfterLast('/')
            if (name != "$id.json" && !newFile.get()) {
                throw GradleException("The update URL $source does not end in $id.json, the file that is uploaded. Fix the URL, or pass -PnewUpdateJson")
            }

            UpdateJson.fetch(source) ?: if (newFile.get()) {
                logger.lifecycle("$source does not exist yet, the update JSON starts empty")
                null
            } else {
                throw GradleException("$source does not exist. If an upload of it was interrupted, run restoreUpdateJson. Otherwise check the URL, or pass -PnewUpdateJson to start a new update JSON")
            }
        }
        val merged = UpdateJson.merge(UpdateJson.parse(fetched), release, force.get())

        val directory = outputDirectory.get().asFile
        directory.listFiles()?.forEach { it.deleteRecursively() }
        directory.mkdirs()
        val output = directory.resolve("$id.json")
        output.writeText(UpdateJson.write(merged))
        directory.resolve("$id.json$SOURCE_SUFFIX").writeText(fetched?.let(UpdateJson::sha1).orEmpty())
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

    /**
     * Constants of the task.
     */
    companion object {

        /**
         * The suffix of the file next to `<id>.json` that holds the SHA-1 of the downloaded file, or nothing for a new
         * file.
         */
        const val SOURCE_SUFFIX = ".source"
    }
}
