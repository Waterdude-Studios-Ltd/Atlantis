package de.waterdu.atlantis.addon.gradle.remote

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/**
 * Tests how [PrivateFiles] limits a file to its owner.
 */
class PrivateFilesTest {

    @TempDir
    lateinit var dir: File

    private val warnings = mutableListOf<String>()

    /**
     * Checks that a new file and a file that others could read are limited to their owner, without a warning.
     */
    @Test
    fun onlyTheOwnerHasTheFile() {
        assumeTrue(Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix"), "the drive has POSIX permissions")
        val file = dir.resolve("rcon.password").toPath()

        PrivateFiles.ownerOnly(file, warnings::add)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))

        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))
        PrivateFiles.ownerOnly(file, warnings::add)
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertEquals(emptyList<String>(), warnings)
    }

    /**
     * Checks that a file on a drive without POSIX permissions, here a zip file, is left alone without a warning.
     */
    @Test
    fun aDriveWithoutPosixPermissionsIsLeftAlone() {
        FileSystems.newFileSystem(URI("jar:${dir.resolve("drive.zip").toURI()}"), mapOf("create" to "true")).use { drive ->
            val file = drive.getPath("/rcon.password")

            PrivateFiles.ownerOnly(file, warnings::add)

            assertFalse(Files.exists(file))
            assertEquals(emptyList<String>(), warnings)
        }
    }

    /**
     * Checks that permissions that cannot be set give a warning and no error.
     */
    @Test
    fun aFailureIsOnlyAWarning() {
        assumeTrue(Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix"), "the drive has POSIX permissions")
        val folder = dir.resolve("locked").apply { mkdirs() }
        assumeTrue(folder.setWritable(false) && !folder.canWrite(), "the folder can be made read-only")

        try {
            PrivateFiles.ownerOnly(folder.resolve("rcon.password").toPath(), warnings::add)
        } finally {
            folder.setWritable(true)
        }

        assertEquals(1, warnings.size)
        assertTrue("rcon.password" in warnings.single(), warnings.single())
    }
}
