import com.jcraft.jsch.ChannelSftp
import de.waterdu.atlantis.addon.gradle.remote.RemoteFiles
import de.waterdu.atlantis.addon.gradle.remote.SftpTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Regenerates the index page of the Maven repository from the artifacts on the server, and restores the files whose
 * upload was interrupted, see [RemoteFiles].
 */
@DisableCachingByDefault(because = "Reads and writes a remote server")
abstract class UpdateMavenIndex : SftpTask() {

    @get:Input
    abstract val mavenPath: Property<String>

    @get:Input
    abstract val repositoryUrl: Property<String>

    @get:Internal
    abstract val output: RegularFileProperty

    /**
     * Regenerates the index page.
     */
    @TaskAction
    fun update() = withSftp { sftp -> update(sftp) }

    /**
     * Regenerates the index page over a connected channel.
     *
     * @param sftp the connected channel
     */
    internal fun update(sftp: ChannelSftp) {
        val files = RemoteFiles(sftp, dryRun.get(), logger)
        MavenIndex.update(files, mavenPath.get(), RepositoryView.Sftp(files, mavenPath.get()), repositoryUrl.get(), output.get().asFile, dryRun.get(), logger)
    }
}
