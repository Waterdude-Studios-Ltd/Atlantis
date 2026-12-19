package de.waterdu.atlantis.addon.gradle

import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.kotlin.dsl.named
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import org.junit.jupiter.api.Test as JUnitTest

/**
 * Tests the addon file that [AddonFile] writes beside the jar.
 */
class AddonFileTest {

    /**
     * Checks that `addonFile` copies the jar byte for byte to `build/libs/<name>-<version>.addon`, and that the jar
     * stays the only artifact of the project.
     *
     * @param directory a temporary project directory
     */
    @JUnitTest
    fun theAddonFileIsACopyOfTheJar(@TempDir directory: File) {
        val project = project(directory, enabled = false)
        val task = project.tasks.named<AddonFile>(AddonFile.TASK).get()
        val jar = task.jar.get().asFile
        val bytes = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3)
        jar.parentFile.mkdirs()
        jar.writeBytes(bytes)

        task.copy()

        assertEquals(project.layout.buildDirectory.file("libs/example-1.0.0.addon").get().asFile, task.addonFile.get().asFile)
        assertEquals(project.layout.buildDirectory.file("libs/example-1.0.0.jar").get().asFile, jar)
        assertArrayEquals(bytes, task.addonFile.get().asFile.readBytes())
        assertEquals(listOf(jar), project.configurations.getByName("runtimeElements").artifacts.files.files.toList())
    }

    /**
     * Checks that `assemble` writes the addon file only when `addon { addonFile = true }` asks for it.
     *
     * @param directory a temporary project directory
     */
    @JUnitTest
    fun assembleWritesTheAddonFileWhenAsked(@TempDir directory: File) {
        assertFalse(AddonFile.TASK in assembleDependencies(project(directory.resolve("off"), enabled = false)))
        assertTrue(AddonFile.TASK in assembleDependencies(project(directory.resolve("on"), enabled = true)))
    }

    /**
     * Makes a project `example` with the version `1.0.0`, the `java` plugin and the `addonFile` task.
     *
     * @param directory the project directory
     * @param enabled whether `assemble` writes the addon file
     * @return the project
     */
    private fun project(directory: File, enabled: Boolean): Project {
        val project = ProjectBuilder.builder().withName("example").withProjectDir(directory).build()
        project.version = "1.0.0"
        project.pluginManager.apply("java")
        AddonFile.configure(project, project.provider { enabled })
        return project
    }

    /**
     * @param project the project
     * @return the names of the tasks that `assemble` depends on
     */
    private fun assembleDependencies(project: Project): Set<String> {
        val assemble = project.tasks.getByName("assemble")
        return assemble.taskDependencies.getDependencies(assemble).map(Task::getName).toSet()
    }
}
