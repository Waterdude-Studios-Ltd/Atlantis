import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Tests the structure of the universal jar that [UniversalJars] writes, with small loader jars.
 */
class UniversalJarTest {

    private val spec = UniversalJars.Spec(
        id = "atlantis",
        name = "Atlantis",
        version = "9.4.0",
        minecraft = "1.21.1",
        group = "de.waterdu.atlantis",
        description = "Collection of utilities.",
        authors = listOf("Sam Plummer"),
        license = "MIT, LGPLv3",
        homepage = "https://waterdu.de/",
        sources = "https://github.com/Waterdude-Studios-Ltd/Atlantis",
    )

    /**
     * Checks the entries, the manifest and the metadata files of the universal jar, and that the nested jars are the
     * loader jars unchanged.
     */
    @Test
    fun theUniversalJarNestsBothLoaderJars(@TempDir directory: File) {
        val (fabric, neoForge) = loaderJars(directory)
        val output = directory.resolve(spec.fileName)
        UniversalJars.write(output, fabric, neoForge, spec)

        assertEquals(listOf<String>(), UniversalJars.verify(output, spec))
        JarFile(output).use { jar ->
            val names = jar.entries().asSequence().map(ZipEntry::getName).toList()
            assertEquals(JarFile.MANIFEST_NAME, names.first())
            assertEquals(
                setOf(
                    JarFile.MANIFEST_NAME,
                    "fabric.mod.json",
                    "atlantis.png",
                    "META-INF/jarjar/metadata.json",
                    "META-INF/jarjar/atlantis-neoforge-9.4.0+1.21.1.jar",
                    "META-INF/jars/atlantis-fabric-9.4.0+1.21.1.jar",
                    "META-INF/versions/21/de/waterdu/atlantis/agent/AtlantisAgent.class",
                    "META-INF/versions/21/de/waterdu/atlantis/agent/Attacher.class",
                ),
                names.toSet(),
            )

            val attributes = jar.manifest.mainAttributes
            assertEquals("true", attributes.getValue("Multi-Release"))
            assertEquals("LIBRARY", attributes.getValue("FMLModType"))
            assertEquals("atlantis_universal", attributes.getValue("Automatic-Module-Name"))
            assertEquals("de.waterdu.atlantis.agent.AtlantisAgent", attributes.getValue("Premain-Class"))
            assertEquals("de.waterdu.atlantis.agent.AtlantisAgent", attributes.getValue("Agent-Class"))
            assertEquals("true", attributes.getValue("Can-Redefine-Classes"))
            assertEquals("true", attributes.getValue("Can-Retransform-Classes"))

            assertArrayEquals(fabric.readBytes(), jar.read(spec.fabricEntry))
            assertArrayEquals(neoForge.readBytes(), jar.read(spec.neoForgeEntry))
        }
    }

    /**
     * Checks the root `fabric.mod.json`: its own ID, the nested Fabric jar and the marker that `FabricTridentHost`
     * reads.
     */
    @Test
    fun theFabricMetadataNamesTheNestedJar() {
        val json = JsonSlurper().parseText(UniversalJars.fabricModJson(spec)) as Map<*, *>

        assertEquals("atlantis_universal", json["id"])
        assertEquals("9.4.0", json["version"])
        assertEquals(listOf(mapOf("file" to "META-INF/jars/atlantis-fabric-9.4.0+1.21.1.jar")), json["jars"])
        assertEquals(mapOf("atlantis:universal_jar" to true), json["custom"])
        assertEquals(null, json["depends"])
    }

    /**
     * Checks `META-INF/jarjar/metadata.json`: the same identifier as the NeoForge jar on Maven, and its path.
     */
    @Test
    fun theNeoForgeMetadataNamesTheNestedJar() {
        val json = JsonSlurper().parseText(UniversalJars.jarJarMetadata(spec)) as Map<*, *>
        val jar = (json["jars"] as List<*>).single() as Map<*, *>

        assertEquals(mapOf("group" to "de.waterdu.atlantis", "artifact" to "atlantis-neoforge"), jar["identifier"])
        assertEquals(mapOf("range" to "[9.4.0,)", "artifactVersion" to "9.4.0"), jar["version"])
        assertEquals("META-INF/jarjar/atlantis-neoforge-9.4.0+1.21.1.jar", jar["path"])
        assertEquals(false, jar["isObfuscated"])
    }

    /**
     * Checks that the same inputs give the same bytes.
     */
    @Test
    fun theJarIsReproducible(@TempDir directory: File) {
        val (fabric, neoForge) = loaderJars(directory)
        val first = directory.resolve("first.jar")
        val second = directory.resolve("second.jar")
        UniversalJars.write(first, fabric, neoForge, spec)
        UniversalJars.write(second, fabric, neoForge, spec)

        assertArrayEquals(first.readBytes(), second.readBytes())
    }

    /**
     * Checks that the check finds a class outside the agent folder, a mod file at the root and a missing nested jar.
     */
    @Test
    fun theCheckFindsAWrongLayout(@TempDir directory: File) {
        val (fabric, neoForge) = loaderJars(directory)
        val good = directory.resolve("good.jar")
        UniversalJars.write(good, fabric, neoForge, spec)

        val bad = directory.resolve("bad.jar")
        ZipFile(good).use { source ->
            ZipOutputStream(bad.outputStream()).use { output ->
                for (entry in source.entries()) {
                    if (entry.name == spec.fabricEntry) {
                        continue
                    }

                    output.putNextEntry(ZipEntry(entry.name))
                    output.write(source.getInputStream(entry).readBytes())
                    output.closeEntry()
                }
                output.putNextEntry(ZipEntry("de/waterdu/atlantis/Atlantis.class"))
                output.write(classFile())
                output.closeEntry()
                output.putNextEntry(ZipEntry("META-INF/neoforge.mods.toml"))
                output.closeEntry()
            }
        }

        val problems = UniversalJars.verify(bad, spec)
        assertTrue(problems.any { "de/waterdu/atlantis/Atlantis.class" in it }, problems.toString())
        assertTrue(problems.any { "META-INF/neoforge.mods.toml is at the root" in it }, problems.toString())
        assertTrue(problems.any { "The nested jar ${spec.fabricEntry} is missing" in it }, problems.toString())
    }

    /**
     * Checks that a NeoForge jar without the agent classes fails the build.
     */
    @Test
    fun aNeoForgeJarWithoutTheAgentFails(@TempDir directory: File) {
        val (fabric, _) = loaderJars(directory)
        val neoForge = jar(directory.resolve("plain-neoforge.jar"), mapOf("META-INF/neoforge.mods.toml" to ByteArray(0)))

        assertThrows(GradleException::class.java) {
            UniversalJars.write(directory.resolve("out.jar"), fabric, neoForge, spec)
        }
    }

    /**
     * Makes a small Fabric jar and a small NeoForge jar with the agent classes.
     *
     * @param directory the directory for the jars
     * @return the Fabric jar and the NeoForge jar
     */
    private fun loaderJars(directory: File): Pair<File, File> {
        val agent = mapOf(
            "de/waterdu/atlantis/agent/AtlantisAgent.class" to classFile(),
            "de/waterdu/atlantis/agent/Attacher.class" to classFile(),
        )
        val fabric = jar(directory.resolve("fabric.jar"), agent + mapOf("fabric.mod.json" to "{}".toByteArray()))
        val neoForge = jar(directory.resolve("neoforge.jar"), agent + mapOf(
            "META-INF/neoforge.mods.toml" to ByteArray(0),
            "atlantis.png" to byteArrayOf(1, 2, 3),
        ))
        return fabric to neoForge
    }

    /**
     * Writes a jar with the entries.
     *
     * @param file the jar to write
     * @param entries the names and contents of the entries
     * @return the jar
     */
    private fun jar(file: File, entries: Map<String, ByteArray>): File {
        val temporary = Files.createTempFile(file.parentFile.toPath(), file.name, ".tmp")
        ZipOutputStream(Files.newOutputStream(temporary)).use { output ->
            entries.forEach { (name, bytes) ->
                output.putNextEntry(ZipEntry(name))
                output.write(bytes)
                output.closeEntry()
            }
        }
        Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return file
    }

    /**
     * @return the header of a Java 21 class file
     */
    private fun classFile() = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte(), 0, 0, 0, 65)

    /**
     * @param name the name of the entry
     * @return the bytes of the entry
     */
    private fun JarFile.read(name: String): ByteArray = getInputStream(getEntry(name)).use { it.readBytes() }
}
