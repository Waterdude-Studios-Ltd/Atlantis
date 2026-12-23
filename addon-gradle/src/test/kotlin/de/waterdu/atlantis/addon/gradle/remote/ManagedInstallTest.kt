package de.waterdu.atlantis.addon.gradle.remote

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Tests [ManagedInstall].
 */
class ManagedInstallTest {

    @TempDir
    lateinit var dir: File

    /**
     * Checks that only files in the link folder become hard links, and that a file from anywhere else, such as a jar of
     * `~/.m2` that a local publish writes again in place, is a copy with one link. It also checks that a write to the
     * source of a copy in place does not reach the game folder.
     */
    @Test
    fun onlyFilesFromTheLinkFolderAreLinked() {
        val cache = dir.resolve("cache")
        val downloaded = file(cache.resolve("Pixelmon.jar"), "pixelmon")
        val local = file(dir.resolve("m2/atlantis.jar"), "atlantis")
        val root = dir.resolve("server")

        ManagedInstall.install(root, mapOf("mods" to listOf(downloaded, local)), linkFrom = cache)

        val linked = root.resolve("mods/Pixelmon.jar").toPath()
        val copied = root.resolve("mods/atlantis.jar").toPath()
        assertTrue(Files.isSameFile(downloaded.toPath(), linked), "the download is a hard link")
        assertFalse(Files.isSameFile(local.toPath(), copied), "the local file is a copy")
        if ("unix" in dir.toPath().fileSystem.supportedFileAttributeViews()) {
            assertEquals(1, Files.getAttribute(copied, "unix:nlink"))
            assertEquals(1, Files.getAttribute(local.toPath(), "unix:nlink"))
        }

        local.outputStream().use { it.write("changed in place".toByteArray()) }
        assertEquals("atlantis", copied.toFile().readText(), "a write to the source in place does not reach the copy")

        ManagedInstall.install(root, mapOf("mods" to listOf(downloaded, local)))
        assertFalse(Files.isSameFile(downloaded.toPath(), linked), "without a link folder, every file is a copy")
        assertEquals("changed in place", copied.toFile().readText(), "a changed source is copied again")
    }

    /**
     * Checks that an install that fails midway lists the files that it placed, so that the next install removes them.
     */
    @Test
    fun aFailureMidwayKeepsTrackOfPlacedFiles() {
        val root = dir.resolve("server")
        val placed = file(dir.resolve("sources/a.jar"), "a")
        val blocked = file(dir.resolve("sources/b.jar"), "b")
        file(root.resolve("mods/b.jar/inside.txt"), "a folder in the way")

        assertThrows(IOException::class.java) {
            ManagedInstall.install(root, mapOf("mods" to listOf(placed, blocked)))
        }
        assertTrue(root.resolve("mods/a.jar").isFile, "the first file was placed before the failure")
        assertTrue("mods/a.jar" in root.resolve(ManagedInstall.MANIFEST).readLines(), "the manifest lists it")

        ManagedInstall.install(root, emptyMap())
        assertFalse(root.resolve("mods/a.jar").exists(), "the next install removes it")
    }

    /**
     * Checks that installs into one game folder from two threads at once do not mix: after each install, the folder
     * holds the files of its manifest and no other managed file.
     */
    @Test
    fun twoInstallsOnOneRootAtOnce() {
        val root = dir.resolve("client")
        val sets = listOf(
            (1..5).map { file(dir.resolve("first/first-$it.jar"), "first $it") },
            (1..5).map { file(dir.resolve("second/second-$it.jar"), "second $it") }
        )
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        val threads = sets.map { files ->
            thread {
                runCatching {
                    repeat(ROUNDS) {
                        ManagedInstall.install(root, mapOf("mods" to files))
                    }
                }.onFailure(failures::add)
            }
        }
        threads.forEach { it.join() }

        assertEquals(emptyList<Throwable>(), failures)
        val manifest = root.resolve(ManagedInstall.MANIFEST).readLines().map { it.removePrefix("mods/") }.toSet()
        assertEquals(manifest, root.resolve("mods").list()?.toSet(), "the folder holds exactly the files of the manifest")
        assertTrue(manifest == sets[0].map { it.name }.toSet() || manifest == sets[1].map { it.name }.toSet())
    }

    /**
     * Checks that a file that is already at its place in the game folder stays, also through a symbolic link to the
     * folder and after the build no longer names it, because it belongs to the author.
     */
    @Test
    fun aFileThatIsAlreadyInTheGameFolderStays() {
        val root = dir.resolve("server")
        val own = file(root.resolve("mods/own.jar"), "own")
        val link = Files.createSymbolicLink(dir.resolve("link").toPath(), root.toPath()).toFile()

        ManagedInstall.install(root, mapOf("mods" to listOf(own)))
        assertEquals("own", own.readText())
        ManagedInstall.install(root, mapOf("mods" to listOf(link.resolve("mods/own.jar"))))
        assertEquals("own", own.readText())

        val client = dir.resolve("client")
        ManagedInstall.install(client, mapOf("mods" to listOf(own)))
        assertEquals("own", client.resolve("mods/own.jar").readText(), "another game folder gets a copy")

        ManagedInstall.install(root, emptyMap())
        assertEquals("own", own.readText(), "the file of the author is not managed")
    }

    /**
     * Checks that a managed file that the build then names as its own source stays.
     */
    @Test
    fun aManagedFileThatBecomesItsOwnSourceStays() {
        val root = dir.resolve("server")
        ManagedInstall.install(root, mapOf("mods" to listOf(file(dir.resolve("sources/a.jar"), "a"))))

        ManagedInstall.install(root, mapOf("mods" to listOf(root.resolve("mods/a.jar"))))

        assertEquals("a", root.resolve("mods/a.jar").readText())
    }

    /**
     * Writes a file and its folders.
     *
     * @param file the file
     * @param text the text of the file
     * @return the file
     */
    private fun file(file: File, text: String): File {
        file.parentFile.mkdirs()
        file.writeText(text)

        return file
    }

    private companion object {
        const val ROUNDS = 50
    }
}
