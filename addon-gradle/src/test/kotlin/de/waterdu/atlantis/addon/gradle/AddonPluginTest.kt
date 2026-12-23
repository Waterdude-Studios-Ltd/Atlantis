package de.waterdu.atlantis.addon.gradle

import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.logging.Logger
import org.gradle.api.logging.Logging
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.Proxy

/**
 * Tests the dependencies that [AddonPlugin] gives an addon, and its checks of `addon.json`.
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
     * Checks that a `client` value that is not `none`, `optional` or `required` fails the build with a message that
     * names the value and the allowed values.
     *
     * @param dir a temporary folder for the `addon.json`
     */
    @Test
    fun checkAddonJsonRefusesAnUnknownClientValue(@TempDir dir: File) {
        val file = dir.addonJson("""{"id": "example", "version": "1.0.0", "client": "sometimes"}""")

        val error = assertThrows(GradleException::class.java) { AddonPlugin().checkAddonJson(file, "10.0.0", null, LOGGER) }

        assertTrue("sometimes" in error.message.orEmpty(), error.message)
        assertTrue("none, optional, required" in error.message.orEmpty(), error.message)
    }

    /**
     * Checks that each allowed `client` value and a valid `client_versions` range pass.
     *
     * @param dir a temporary folder for the `addon.json`
     */
    @Test
    fun checkAddonJsonAcceptsTheClientValues(@TempDir dir: File) {
        for (client in listOf("none", "optional", "required")) {
            val file = dir.addonJson("""{"id": "example", "version": "1.0.0", "client": "$client", "client_versions": ">=1.0 <2 || ^3.1.0"}""")

            assertDoesNotThrow { AddonPlugin().checkAddonJson(file, "10.0.0", null, LOGGER) }
        }
    }

    /**
     * Checks that a `client_versions` value that is not a valid range fails the build with a message that names the
     * field and the value.
     *
     * @param dir a temporary folder for the `addon.json`
     */
    @Test
    fun checkAddonJsonRefusesABadClientVersionsRange(@TempDir dir: File) {
        for (range in listOf(">=banana", "[1.2,2)")) {
            val file = dir.addonJson("""{"id": "example", "version": "1.0.0", "client_versions": "$range"}""")

            val error = assertThrows(GradleException::class.java) { AddonPlugin().checkAddonJson(file, "10.0.0", null, LOGGER) }

            assertTrue("client_versions" in error.message.orEmpty(), error.message)
            assertTrue(range in error.message.orEmpty(), error.message)
        }
    }

    /**
     * Checks that `client_versions` accepts and refuses the same texts as `VersionRange.parse` of Atlantis: a number
     * that is too large for an `int` is refused, and only the characters that Java's `trim` removes count as space
     * around an alternative.
     *
     * @param dir a temporary folder for the `addon.json`
     */
    @Test
    fun checkAddonJsonReadsRangesAsAtlantisDoes(@TempDir dir: File) {
        for (range in listOf("", "*", "X", "||", "1.0 ||", "2147483647", "v1.2.3.4-beta.1+build", "\\u0001>=1.0\\u0001", ">=\\u00011.0", "1.0\\t<2")) {
            val file = dir.addonJson("""{"id": "example", "version": "1.0.0", "client_versions": "$range"}""")

            assertDoesNotThrow({ AddonPlugin().checkAddonJson(file, "10.0.0", null, LOGGER) }, "'$range' is a range")
        }

        for (range in listOf(">=99999999999", "2147483648", "1.99999999999", "1.2.99999999999", "1.2.3.99999999999", "\\u00a0>=1.0", ">=1.0\\u2003", ">=", "1.0 \\u0001 2.0")) {
            val file = dir.addonJson("""{"id": "example", "version": "1.0.0", "client_versions": "$range"}""")

            assertThrows(GradleException::class.java, { AddonPlugin().checkAddonJson(file, "10.0.0", null, LOGGER) }, "'$range' is not a range")
        }
    }

    /**
     * Checks that a `$schema` of another Atlantis version gives a warning that names the schema to use, and that the schema of
     * the highest release, the schema of the version and a schema elsewhere give none.
     */
    @Test
    fun aSchemaOfAnotherVersionGivesAWarning() {
        val schemas = "https://waterdu.de/atlantis/schemas"
        val warning = AddonPlugin().schemaWarning("$schemas/addon-10.1.0-beta1.schema.json", "10.1.0")
        assertTrue("$schemas/addon-10.1.0.schema.json" in warning.orEmpty(), warning)

        for (schema in listOf(null, 1, "$schemas/addon.schema.json", "$schemas/addon-10.1.0.schema.json", "../addon-10.0.0.schema.json")) {
            assertNull(AddonPlugin().schemaWarning(schema, "10.1.0"), "$schema")
        }
        assertNull(AddonPlugin().schemaWarning("$schemas/addon-10.1.0.schema.json", "10.1.0+local"))
    }

    /**
     * Checks that the check of `addon.json` logs the warning about the schema of another Atlantis version.
     *
     * @param dir a temporary folder for the `addon.json`
     */
    @Test
    fun checkAddonJsonWarnsAboutTheSchemaOfAnotherVersion(@TempDir dir: File) {
        val file = dir.addonJson("""{"${'$'}schema": "https://waterdu.de/atlantis/schemas/addon-9.0.0.schema.json", "id": "example", "version": "1.0.0"}""")
        val warnings = mutableListOf<String>()
        val logger = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Logger::class.java)) { _, method, arguments ->
            if (method.name == "warn") {
                warnings += arguments.first().toString()
            }
            null
        } as Logger

        AddonPlugin().checkAddonJson(file, "10.0.0", null, logger)

        assertTrue("addon-10.0.0.schema.json" in warnings.single(), "$warnings")
    }

    /**
     * Writes an `addon.json` into a folder.
     *
     * @param json the contents of the file
     * @return the file
     */
    private fun File.addonJson(json: String): File = resolve("addon.json").apply { writeText(json) }

    /**
     * Gives the coordinates of the dependencies of a configuration.
     *
     * @param configuration the name of the configuration
     * @return the coordinates, as `group:name:version`
     */
    private fun Project.coordinates(configuration: String): List<String> =
        configurations.getByName(configuration).dependencies.map { "${it.group}:${it.name}:${it.version}" }

    /**
     * The shared values of the tests.
     */
    private companion object {

        /**
         * The logger that the tests give to [AddonPlugin.checkAddonJson].
         */
        val LOGGER = Logging.getLogger(AddonPluginTest::class.java)
    }
}
