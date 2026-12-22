package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

/**
 * Uploads the update JSON files that [GenerateUpdateJson] wrote to [remotePath] over SFTP. The task refuses a file
 * whose remote copy changed since [GenerateUpdateJson] read it, unless [force] is set, skips a file that the server
 * already has, and writes each file under a temporary name first. It restores a file whose upload was interrupted before
 * it reads it, see [RemoteFiles]. With [dryRun], the task connects but uploads nothing.
 */
@DisableCachingByDefault(because = "Uploads to a remote server")
abstract class UploadUpdateJson : SftpTask() {

    /**
     * The directory with the generated update JSON files.
     */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val updates: DirectoryProperty

    /**
     * The remote directory to upload the files to, relative to the SFTP home directory. The task fails with a clear
     * message if it is not set.
     */
    @get:Input
    @get:Optional
    abstract val remotePath: Property<String>

    /**
     * Whether to upload a file although its remote copy changed since it was read. Defaults to `false`.
     */
    @get:Input
    abstract val force: Property<Boolean>

    init {
        force.convention(false)
    }

    /**
     * Uploads each JSON file in [updates].
     */
    @TaskAction
    fun upload() {
        updateFiles()
        rootOf(remotePath)
        withSftp { sftp -> upload(sftp) }
    }

    /**
     * Uploads each JSON file in [updates] over a connected channel.
     *
     * @param sftp the connected channel
     */
    internal fun upload(sftp: ChannelSftp) {
        val root = rootOf(remotePath)
        val server = RemoteFiles(sftp, dryRun.get(), logger)
        for (file in updateFiles()) {
            val target = "$root/${file.name}"
            val remote = server.read(target)
            val local = file.readText()
            if (remote == local) {
                logger.lifecycle("$target is up to date")
                continue
            }

            val source = file.resolveSibling(file.name + GenerateUpdateJson.SOURCE_SUFFIX)
            if (source.isFile && !force.get()) {
                val expected = source.readText().trim()
                val actual = remote?.let(UpdateJson::sha1).orEmpty()
                if (expected != actual) {
                    throw GradleException("$target changed on the server since it was read. Run generateUpdateJson again, or pass -Pforce")
                }
            }

            if (dryRun.get()) {
                logger.lifecycle("Would upload ${file.name} -> $target")
            } else {
                server.put(file, target)
                logger.lifecycle("Uploaded $target to ${host.get()}")
            }
        }
    }

    /**
     * Gives the JSON files in [updates].
     *
     * @return the files, sorted
     * @throws GradleException if there is none
     */
    private fun updateFiles(): List<File> {
        val files = updates.get().asFile.listFiles { file -> file.isFile && file.extension == "json" }.orEmpty().sorted()
        if (files.isEmpty()) {
            throw GradleException("No update JSON in ${updates.get().asFile}")
        }

        return files
    }

    /**
     * Helpers that [RestoreUpdateJson] uses too.
     */
    internal companion object {

        /**
         * Gives the remote folder of the update JSON files.
         *
         * @param remotePath the property of the task
         * @return the folder, without a trailing `/`
         * @throws GradleException if the property is not set
         */
        fun rootOf(remotePath: Property<String>): String = remotePath.orNull?.trimEnd('/')
            ?: throw GradleException("No remote path is set for the update JSON. Set the Gradle property addon.updates.sftp.path (or waterdude.sftp.updatesPath) to its folder on the SFTP server")
    }
}
