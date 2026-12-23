import de.waterdu.atlantis.addon.gradle.remote.Downloads
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask

/**
 * Writes the SHA-256 of the files that the runs download into the root `gradle.properties`, after a change of their
 * versions. It downloads each file from its author into the download cache of the addon runs, also if the cache has it,
 * and warns if the cached file was another one. The runs then accept only these files, so compare the hashes with those
 * that the author publishes, if there are any.
 */
@UntrackedTask(because = "it writes the gradle.properties that the build reads")
abstract class UpdateRunChecksums : DefaultTask() {

    /**
     * The URL of each file, by the property of its SHA-256.
     */
    @get:Input
    abstract val urls: MapProperty<String, String>

    /**
     * The name of each file in the cache, by the property of its SHA-256.
     */
    @get:Input
    abstract val fileNames: MapProperty<String, String>

    /**
     * The download cache of the addon runs.
     */
    @get:Internal
    abstract val cache: DirectoryProperty

    /**
     * The properties file to change.
     */
    @get:Internal
    abstract val propertiesFile: RegularFileProperty

    /**
     * Downloads the files and writes their hashes. It writes nothing if a download fails.
     *
     * @throws GradleException if a download fails, or the file does not have a property
     */
    @TaskAction
    fun update() {
        val hashes = urls.get().toSortedMap().mapValues { (property, url) ->
            val file = cache.get().asFile.resolve(fileNames.getting(property).get())
            val cached = if (file.isFile) Downloads.sha256(file) else null
            Downloads.fetch(url, file)

            val hash = Downloads.sha256(file)
            logger.lifecycle("${file.name}: $hash")
            if (cached != null && cached != hash) {
                logger.warn("${file.name} in the cache had the SHA-256 $cached. The download replaced it.")
            }

            hash
        }

        val target = propertiesFile.get().asFile
        target.writeText(withValues(target.readText(), hashes))
    }

    companion object {

        /**
         * Sets the values of properties in the text of a properties file, and keeps every other line.
         *
         * @param text the text
         * @param values the new values by property
         * @return the new text
         * @throws GradleException if the text does not have a property
         */
        fun withValues(text: String, values: Map<String, String>): String {
            val left = values.toMutableMap()
            val lines = text.split("\n").map { line ->
                val key = line.substringBefore('=').trim()
                if ('=' in line) left.remove(key)?.let { "$key=$it" } ?: line else line
            }
            if (left.isNotEmpty()) {
                throw GradleException("The properties file has no ${left.keys.joinToString(", ")}.")
            }

            return lines.joinToString("\n")
        }
    }
}
