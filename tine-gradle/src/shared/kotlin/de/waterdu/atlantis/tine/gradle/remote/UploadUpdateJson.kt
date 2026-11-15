package de.waterdu.atlantis.tine.gradle.remote

import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Uploads the update JSON files that [GenerateUpdateJson] wrote to [remotePath] over SFTP. With [dryRun], the task
 * connects but uploads nothing.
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
     * The remote directory to upload the files to, relative to the SFTP home directory.
     */
    @get:Input
    abstract val remotePath: Property<String>

    /**
     * Uploads each JSON file in [updates].
     */
    @TaskAction
    fun upload() {
        val files = updates.get().asFile.listFiles { file -> file.isFile && file.extension == "json" }.orEmpty().sorted()
        if (files.isEmpty()) {
            throw GradleException("No update JSON in ${updates.get().asFile}")
        }
        val root = remotePath.get().trimEnd('/')
        withSftp { sftp ->
            if (!dryRun.get()) {
                sftp.mkdirs(root)
            }
            for (file in files) {
                val target = "$root/${file.name}"
                if (dryRun.get()) {
                    logger.lifecycle("Would upload ${file.name} -> $target")
                } else {
                    sftp.put(file.path, target)
                    logger.lifecycle("Uploaded $target to ${host.get()}")
                }
            }
        }
    }
}
