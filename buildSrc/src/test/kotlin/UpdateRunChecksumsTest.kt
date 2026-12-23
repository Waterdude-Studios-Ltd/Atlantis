import de.waterdu.atlantis.addon.gradle.remote.Downloads
import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests how [UpdateRunChecksums] writes the hashes of local files.
 */
class UpdateRunChecksumsTest {

    /**
     * The temporary folder of a test.
     */
    @TempDir
    lateinit var dir: File

    /**
     * Checks that the task downloads a missing file and one that the cache has, and changes only the lines of the
     * hashes.
     */
    @Test
    fun onlyTheHashesChange() {
        val remote = dir.resolve("remote.bin").apply { writeText("new") }
        val cached = dir.resolve("cache/cached.bin").apply { parentFile.mkdirs() }.apply { writeText("cached") }
        val properties = dir.resolve("gradle.properties").apply { writeText("# a_sha256=comment\na_sha256=old\n\nb_sha256=\nother=1\n") }

        update(remote, properties)

        assertEquals("new", cached.readText())
        assertEquals("# a_sha256=comment\na_sha256=${Downloads.sha256(remote)}\n\nb_sha256=${Downloads.sha256(remote)}\nother=1\n", properties.readText())
    }

    /**
     * Checks that a property that the file does not have fails.
     */
    @Test
    fun aMissingPropertyFails() {
        val error = assertThrows(GradleException::class.java) { UpdateRunChecksums.withValues("a=1", mapOf("b" to "2")) }

        assertEquals("The properties file has no b.", error.message)
    }

    /**
     * Runs the task for the properties `a_sha256`, whose file is not in the cache, and `b_sha256`, whose file is.
     *
     * @param remote the file that both URLs give
     * @param properties the properties file
     */
    private fun update(remote: File, properties: File) {
        val task = ProjectBuilder.builder().build().tasks.register("updateRunChecksums", UpdateRunChecksums::class.java).get()
        val url = remote.toURI().toString()
        task.urls.set(mapOf("a_sha256" to url, "b_sha256" to url))
        task.fileNames.set(mapOf("a_sha256" to "missing.bin", "b_sha256" to "cached.bin"))
        task.cache.set(dir.resolve("cache"))
        task.propertiesFile.set(properties)
        task.update()
    }
}
