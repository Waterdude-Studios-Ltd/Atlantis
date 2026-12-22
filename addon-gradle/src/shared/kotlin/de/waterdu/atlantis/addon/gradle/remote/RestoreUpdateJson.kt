package de.waterdu.atlantis.addon.gradle.remote

import com.jcraft.jsch.ChannelSftp
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Restores the update JSON files in [remotePath] whose upload was interrupted, see [RemoteFiles]. It runs before
 * [GenerateUpdateJson] when an upload is requested, because that task reads the file from its public URL, which gives
 * 404 while only the old copy is on the server.
 */
@DisableCachingByDefault(because = "Works on a remote server")
abstract class RestoreUpdateJson : SftpTask() {

    /**
     * The remote folder of the update JSON files, relative to the SFTP home directory. The task fails with a clear
     * message if it is not set.
     */
    @get:Input
    @get:Optional
    abstract val remotePath: Property<String>

    /**
     * Restores the files.
     */
    @TaskAction
    fun restore() {
        UploadUpdateJson.rootOf(remotePath)
        withSftp { sftp -> restore(sftp) }
    }

    /**
     * Restores the files over a connected channel.
     *
     * @param sftp the connected channel
     */
    internal fun restore(sftp: ChannelSftp) {
        RemoteFiles(sftp, dryRun.get(), logger).restore(UploadUpdateJson.rootOf(remotePath))
    }
}
