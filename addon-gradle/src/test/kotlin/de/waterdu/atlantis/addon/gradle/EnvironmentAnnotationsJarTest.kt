package de.waterdu.atlantis.addon.gradle

import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Tests the jar of [EnvironmentAnnotationsJar].
 */
class EnvironmentAnnotationsJarTest {

    /**
     * Checks that the jar has the same bytes in a time zone west and east of UTC, so that the build cache can share it.
     *
     * @param dir a temporary folder for the jars
     */
    @Test
    fun theJarDoesNotDependOnTheTimeZone(@TempDir dir: File) {
        val loader = dir.resolve("loader.jar")
        ZipOutputStream(loader.outputStream()).use { zip ->
            for (name in listOf("net/fabricmc/api/EnvType.class", "net/fabricmc/api/Environment.class")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }

        val west = write(dir, loader, "America/Los_Angeles")
        val east = write(dir, loader, "Asia/Tokyo")

        assertArrayEquals(west, east)
    }

    /**
     * Runs the task with a default time zone.
     *
     * @param dir the folder for the jar
     * @param loader the Fabric Loader jar
     * @param zone the ID of the time zone
     * @return the bytes of the jar
     */
    private fun write(dir: File, loader: File, zone: String): ByteArray {
        val before = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        try {
            val output = dir.resolve("${zone.replace('/', '-')}.jar")
            val task = ProjectBuilder.builder().withProjectDir(dir).build().tasks.create("annotations", EnvironmentAnnotationsJar::class.java)
            task.loader.from(loader)
            task.outputFile.set(output)
            task.write()
            return output.readBytes()
        } finally {
            TimeZone.setDefault(before)
        }
    }
}
