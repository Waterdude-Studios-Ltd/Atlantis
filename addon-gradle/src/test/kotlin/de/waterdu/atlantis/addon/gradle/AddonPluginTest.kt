package de.waterdu.atlantis.addon.gradle

import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Tests the dependencies that [AddonPlugin] gives an addon.
 */
class AddonPluginTest {

    /**
     * Checks that Atlantis' common jar is on the compile classpath, and on the processor path so that the build runs
     * Atlantis' annotation processors, with the same coordinates.
     */
    @Test
    fun atlantisCommonIsCompiledAgainstAndRunsItsProcessors() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("java")
        project.configurations.create("modCompileOnly")
        val versions = AddonVersions.load { null }.copy(group = "de.waterdu.atlantis", atlantis = "10.0.0", minecraft = "1.21.1")

        project.addAtlantisCommon(versions)

        val expected = listOf("de.waterdu.atlantis:atlantis-common:10.0.0+1.21.1")
        assertEquals(expected, project.coordinates("modCompileOnly"))
        assertEquals(expected, project.coordinates("annotationProcessor"))
    }

    /**
     * Gives the coordinates of the dependencies of a configuration.
     *
     * @param configuration the name of the configuration
     * @return the coordinates, as `group:name:version`
     */
    private fun Project.coordinates(configuration: String): List<String> =
        configurations.getByName(configuration).dependencies.map { "${it.group}:${it.name}:${it.version}" }
}
