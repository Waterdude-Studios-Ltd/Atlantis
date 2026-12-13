import groovy.json.JsonSlurper
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.util.zip.ZipInputStream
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
    )

    private val fabricMetadata = """
        {
          "schemaVersion": 1,
          "id": "atlantis",
          "version": "9.4.0",
          "name": "Atlantis",
          "icon": "atlantis.png",
          "entrypoints": { "preLaunch": ["de.waterdu.atlantis.AtlantisFabricPreLaunch"], "main": ["de.waterdu.atlantis.AtlantisFabric"] },
          "accessWidener": "atlantis.accesswidener",
          "mixins": ["atlantis.mixins.json", "atlantis.fabric.mixins.json"],
          "depends": { "fabricloader": ">=0.16.14", "minecraft": "1.21.1" },
          "custom": { "atlantis:updates_url": "https://waterdu.de/atlantis/updates/atlantis.json" },
          "jars": [{ "file": "META-INF/jars/caffeine-3.2.4.jar" }]
        }
    """.trimIndent()

    /**
     * Checks the entries and the manifest of the universal jar, that the NeoForge jar is nested unchanged, and that
     * the nested Fabric jar keeps every entry except those that move to the root, with its own `fabric.mod.json`.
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
                    "atlantis.accesswidener",
                    "META-INF/atlantis/permissions.json",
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

            assertArrayEquals(neoForge.readBytes(), jar.read(spec.neoForgeEntry))
            assertArrayEquals("accessible class net/minecraft/world/level/Level".toByteArray(), jar.read("atlantis.accesswidener"))
            assertArrayEquals("{}".toByteArray(), jar.read("META-INF/atlantis/permissions.json"))

            val original = entries(fabric.readBytes())
            val nested = entries(jar.read(spec.fabricEntry))
            assertEquals(original.keys - setOf("atlantis.accesswidener", "META-INF/atlantis/permissions.json"), nested.keys)
            for (name in nested.keys - "fabric.mod.json") {
                assertArrayEquals(original.getValue(name), nested.getValue(name), name)
            }
        }
    }

    /**
     * Checks the root `fabric.mod.json`: the metadata of the Fabric jar, with the nested Fabric jar and the marker
     * that `FabricTridentHost` reads.
     */
    @Test
    fun theRootFabricMetadataIsTheModAtlantis() {
        val metadata = JsonSlurper().parseText(fabricMetadata) as Map<*, *>
        val json = JsonSlurper().parseText(UniversalJars.fabricModJson(metadata, spec)) as Map<*, *>

        assertEquals("atlantis", json["id"])
        assertEquals("9.4.0", json["version"])
        assertEquals(metadata["entrypoints"], json["entrypoints"])
        assertEquals(metadata["mixins"], json["mixins"])
        assertEquals("atlantis.accesswidener", json["accessWidener"])
        assertEquals(metadata["depends"], json["depends"])
        assertEquals(listOf(mapOf("file" to "META-INF/jars/atlantis-fabric-9.4.0+1.21.1.jar")), json["jars"])
        assertEquals(
            mapOf("atlantis:updates_url" to "https://waterdu.de/atlantis/updates/atlantis.json", "atlantis:universal_jar" to true),
            json["custom"],
        )
    }

    /**
     * Checks the `fabric.mod.json` of the nested Fabric jar: a library entry as Loom makes it, which keeps the nested
     * jars and declares nothing that only a mod may declare.
     */
    @Test
    fun theNestedFabricMetadataIsALibrary() {
        val metadata = JsonSlurper().parseText(fabricMetadata) as Map<*, *>
        val json = JsonSlurper().parseText(UniversalJars.fabricLibraryJson(metadata, spec)) as Map<*, *>

        assertEquals(
            mapOf(
                "schemaVersion" to 1,
                "id" to "de_waterdu_atlantis_atlantis-fabric",
                "version" to "9.4.0",
                "name" to "atlantis-fabric",
                "jars" to listOf(mapOf("file" to "META-INF/jars/caffeine-3.2.4.jar")),
                "custom" to mapOf("fabric-loom:generated" to true, "modmenu" to mapOf("parent" to "atlantis")),
            ),
            json,
        )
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
     * Checks that the check finds a class at the root, a mod file at the root, a missing nested jar and a missing
     * access widener.
     */
    @Test
    fun theCheckFindsAWrongLayout(@TempDir directory: File) {
        val (fabric, neoForge) = loaderJars(directory)
        val good = directory.resolve("good.jar")
        UniversalJars.write(good, fabric, neoForge, spec)

        val bad = rewrite(good, directory.resolve("bad.jar"), setOf(spec.fabricEntry, "atlantis.accesswidener"), mapOf(
            "de/waterdu/atlantis/Atlantis.class" to classFile(),
            "META-INF/neoforge.mods.toml" to ByteArray(0),
        ))

        val problems = UniversalJars.verify(bad, spec)
        assertTrue(problems.any { "de/waterdu/atlantis/Atlantis.class" in it }, problems.toString())
        assertTrue(problems.any { "META-INF/neoforge.mods.toml is at the root" in it }, problems.toString())
        assertTrue(problems.any { "The nested jar ${spec.fabricEntry} is missing" in it }, problems.toString())
        assertTrue(problems.any { "The access widener atlantis.accesswidener is not at the root" in it }, problems.toString())
    }

    /**
     * Checks that the check finds a nested Fabric jar that is still the mod, or that still holds a file that must be
     * at the root.
     */
    @Test
    fun theCheckFindsANestedJarThatIsStillTheMod(@TempDir directory: File) {
        val (fabric, neoForge) = loaderJars(directory)
        val good = directory.resolve("good.jar")
        UniversalJars.write(good, fabric, neoForge, spec)

        val bad = rewrite(good, directory.resolve("bad.jar"), setOf(spec.fabricEntry), mapOf(spec.fabricEntry to fabric.readBytes()))

        val problems = UniversalJars.verify(bad, spec)
        assertTrue(problems.any { "has the ID atlantis, not de_waterdu_atlantis_atlantis-fabric" in it }, problems.toString())
        assertTrue(problems.any { "declares mixins, which only the root may declare" in it }, problems.toString())
        assertTrue(problems.any { "META-INF/atlantis/permissions.json is in the nested Fabric jar" in it }, problems.toString())
        assertFalse(problems.any { "lists META-INF/jars/caffeine-3.2.4.jar" in it }, problems.toString())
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
     * Checks that a Fabric jar without `fabric.mod.json` fails the build.
     */
    @Test
    fun aFabricJarWithoutMetadataFails(@TempDir directory: File) {
        val (_, neoForge) = loaderJars(directory)
        val fabric = jar(directory.resolve("plain-fabric.jar"), mapOf("de/waterdu/atlantis/Atlantis.class" to classFile()))

        assertThrows(GradleException::class.java) {
            UniversalJars.write(directory.resolve("out.jar"), fabric, neoForge, spec)
        }
    }

    /**
     * Makes a small Fabric jar with its metadata, a nested library, an access widener and a permission manifest, and a
     * small NeoForge jar with the agent classes.
     *
     * @param directory the directory for the jars
     * @return the Fabric jar and the NeoForge jar
     */
    private fun loaderJars(directory: File): Pair<File, File> {
        val agent = mapOf(
            "de/waterdu/atlantis/agent/AtlantisAgent.class" to classFile(),
            "de/waterdu/atlantis/agent/Attacher.class" to classFile(),
        )
        val caffeine = jar(directory.resolve("caffeine.jar"), mapOf("fabric.mod.json" to "{}".toByteArray()))
        val fabric = jar(directory.resolve("fabric.jar"), agent + mapOf(
            "fabric.mod.json" to fabricMetadata.toByteArray(),
            "META-INF/atlantis/permissions.json" to "{}".toByteArray(),
            "META-INF/jars/caffeine-3.2.4.jar" to caffeine.readBytes(),
            "atlantis.accesswidener" to "accessible class net/minecraft/world/level/Level".toByteArray(),
            "atlantis.mixins.json" to "{}".toByteArray(),
            "data/atlantis/npcs/trainer.json" to "{}".toByteArray(),
            "de/waterdu/atlantis/Atlantis.class" to classFile(),
        ))
        val neoForge = jar(directory.resolve("neoforge.jar"), agent + mapOf(
            "META-INF/neoforge.mods.toml" to ByteArray(0),
            "atlantis.png" to byteArrayOf(1, 2, 3),
        ))
        return fabric to neoForge
    }

    /**
     * Copies a jar without some entries and with others added.
     *
     * @param source the jar to copy
     * @param target the jar to write
     * @param removed the entries to leave out
     * @param added the entries to add
     * @return the target jar
     */
    private fun rewrite(source: File, target: File, removed: Set<String>, added: Map<String, ByteArray>): File {
        val entries = ZipFile(source).use { zip ->
            zip.entries().asSequence().filterNot { it.name in removed }.associate { it.name to zip.getInputStream(it).readBytes() }
        }
        return jar(target, entries + added)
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
     * @param bytes a jar
     * @return the contents of its entries by name
     */
    private fun entries(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(bytes.inputStream()).use { input ->
        generateSequence { input.nextEntry }.associate { it.name to input.readBytes() }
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
