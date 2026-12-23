package de.waterdu.atlantis.addon.gradle.remote

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

/**
 * Downloads a file with [Downloads.fetch]. The file is written under a `.part` name first and moved into place when it
 * is complete, and the connection times out, so a stalled or broken download leaves no bad file.
 */
@DisableCachingByDefault(because = "the file comes from the network, which is faster than a cache")
abstract class DownloadFile : DefaultTask() {

    /**
     * The URL to download.
     */
    @get:Input
    abstract val url: Property<String>

    /**
     * The expected SHA-1 of the file, as hexadecimal digits. Without it, the task checks only the length and, for a jar,
     * that it is a zip file.
     */
    @get:Input
    @get:Optional
    abstract val sha1: Property<String>

    /**
     * The expected SHA-256 of the file, as hexadecimal digits. Without it, the task does not check it.
     */
    @get:Input
    @get:Optional
    abstract val sha256: Property<String>

    /**
     * The file to write.
     */
    @get:OutputFile
    abstract val destination: RegularFileProperty

    /**
     * Downloads [url] into [destination].
     */
    @TaskAction
    fun download() = Downloads.fetch(url.get(), destination.get().asFile, sha1.orNull, sha256.orNull)
}
