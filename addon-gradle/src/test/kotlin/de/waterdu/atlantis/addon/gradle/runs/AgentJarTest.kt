package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry

/**
 * Tests how [AgentJar] extracts Atlantis' agent from the universal Atlantis jar.
 */
class AgentJarTest {

    @TempDir
    lateinit var dir: File

    /**
     * Checks that the agent comes from the release folder of the universal jar, whatever its number, that its classes
     * go to the root of the agent jar, that no other class goes with them, and that the agent jar gets the agent
     * attributes of the universal jar's manifest.
     */
    @Test
    fun theAgentComesFromAnyReleaseFolder() {
        val universal = universalJar("META-INF/versions/22/de/waterdu/atlantis/agent/AtlantisAgent.class", "META-INF/versions/22/de/waterdu/atlantis/agent/Attacher.class")
        val agent = dir.resolve("agent/atlantis-agent.jar")

        AgentJar.extract(universal, agent, 22)

        JarFile(agent).use { jar ->
            val classes = jar.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toSet()
            assertEquals(setOf("de/waterdu/atlantis/agent/AtlantisAgent.class", "de/waterdu/atlantis/agent/Attacher.class"), classes)
            assertEquals("bytes of de/waterdu/atlantis/agent/AtlantisAgent.class", jar.getInputStream(jar.getEntry("de/waterdu/atlantis/agent/AtlantisAgent.class")).readBytes().decodeToString())
            val attributes = jar.manifest.mainAttributes
            assertEquals(AGENT, attributes.getValue("Premain-Class"))
            assertEquals(AGENT, attributes.getValue("Agent-Class"))
            assertEquals("true", attributes.getValue("Can-Redefine-Classes"))
            assertEquals("true", attributes.getValue("Can-Retransform-Classes"))
            assertEquals(null, attributes.getValue("FMLModType"), "the agent jar is not a mod or a library for FML")
        }
    }

    /**
     * Checks that with the agent in more than one release folder, the agent comes from the highest release that the
     * game's Java runs.
     */
    @Test
    fun theHighestReleaseThatJavaRunsIsUsed() {
        val universal = universalJar(
            "META-INF/versions/17/de/waterdu/atlantis/agent/AtlantisAgent.class",
            "META-INF/versions/21/de/waterdu/atlantis/agent/AtlantisAgent.class",
            "META-INF/versions/25/de/waterdu/atlantis/agent/AtlantisAgent.class"
        )
        val agent = dir.resolve("atlantis-agent.jar")

        AgentJar.extract(universal, agent, 21)

        JarFile(agent).use { jar ->
            val bytes = jar.getInputStream(jar.getEntry("de/waterdu/atlantis/agent/AtlantisAgent.class")).readBytes().decodeToString()
            assertEquals("bytes of META-INF/versions/21/de/waterdu/atlantis/agent/AtlantisAgent.class", bytes)
        }
    }

    /**
     * Checks that a universal jar without the agent fails with a message that names the jar and how to go on.
     */
    @Test
    fun aJarWithoutTheAgentFails() {
        val universal = universalJar("de/waterdu/atlantis/Atlantis.class")

        val error = assertThrows(GradleException::class.java) { AgentJar.extract(universal, dir.resolve("atlantis-agent.jar"), 21) }

        assertTrue("universal.jar has no Atlantis agent" in error.message.orEmpty(), error.message)
        assertTrue("addon { hotswap { enabled = false } }" in error.message.orEmpty(), error.message)
    }

    /**
     * Checks that a universal jar whose agent is only for a later Java than the game's fails.
     */
    @Test
    fun anAgentForALaterJavaOnlyFails() {
        val universal = universalJar("META-INF/versions/25/de/waterdu/atlantis/agent/AtlantisAgent.class")

        val error = assertThrows(GradleException::class.java) { AgentJar.extract(universal, dir.resolve("atlantis-agent.jar"), 21) }

        assertTrue("universal.jar has no Atlantis agent for Java 21" in error.message.orEmpty(), error.message)
    }

    /**
     * Checks that a universal jar with the classes of the agent but without `Premain-Class` in its manifest fails.
     */
    @Test
    fun aManifestWithoutThePremainClassFails() {
        val universal = universalJar("META-INF/versions/21/de/waterdu/atlantis/agent/AtlantisAgent.class", premain = false)

        val error = assertThrows(GradleException::class.java) { AgentJar.extract(universal, dir.resolve("atlantis-agent.jar"), 21) }

        assertTrue("universal.jar has no Atlantis agent" in error.message.orEmpty(), error.message)
        assertFalse(dir.resolve("atlantis-agent.jar").exists())
    }

    /**
     * Writes a universal jar with the agent attributes in its manifest.
     *
     * @param entries the names of its entries; each entry holds the text `bytes of <name>`, without the release folder
     *     for the name of a single release
     * @param premain whether the manifest has the attribute `Premain-Class`
     * @return the jar
     */
    private fun universalJar(vararg entries: String, premain: Boolean = true): File {
        val file = dir.resolve("universal.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes.putValue("Multi-Release", "true")
            mainAttributes.putValue("FMLModType", "LIBRARY")
            if (premain) {
                mainAttributes.putValue("Premain-Class", AGENT)
            }

            mainAttributes.putValue("Agent-Class", AGENT)
            mainAttributes.putValue("Can-Redefine-Classes", "true")
            mainAttributes.putValue("Can-Retransform-Classes", "true")
        }
        val single = entries.map { it.substringBefore("/de/") }.distinct().size == 1
        JarOutputStream(file.outputStream(), manifest).use { jar ->
            entries.forEach { name ->
                jar.putNextEntry(ZipEntry(name))
                val text = if (single) name.replace(Regex("^META-INF/versions/\\d+/"), "") else name
                jar.write("bytes of $text".encodeToByteArray())
                jar.closeEntry()
            }
        }
        return file
    }

    private companion object {
        const val AGENT = "de.waterdu.atlantis.agent.AtlantisAgent"
    }
}
