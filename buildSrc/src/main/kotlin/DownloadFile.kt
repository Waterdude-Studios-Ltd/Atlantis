import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Downloads a file. The file is written under a `.part` name first and moved into place when it is complete, and the
 * connection times out, so a stalled or broken download leaves no bad file.
 */
abstract class DownloadFile : DefaultTask() {

    /**
     * The URL to download.
     */
    @get:Input
    abstract val url: Property<String>

    /**
     * The file to write.
     */
    @get:OutputFile
    abstract val destination: RegularFileProperty

    /**
     * Downloads [url] into [destination].
     */
    @TaskAction
    fun download() {
        val target = destination.get().asFile.toPath()
        val partial = target.resolveSibling("${target.fileName}.part")
        Files.createDirectories(target.parent)
        val connection = URI(url.get()).toURL().openConnection().apply {
            connectTimeout = CONNECT_TIMEOUT
            readTimeout = READ_TIMEOUT
        }
        connection.getInputStream().use { input -> Files.copy(input, partial, StandardCopyOption.REPLACE_EXISTING) }
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
    }

    /**
     * The timeouts of the download, in milliseconds.
     */
    private companion object {
        const val CONNECT_TIMEOUT = 20_000
        const val READ_TIMEOUT = 60_000
    }
}
