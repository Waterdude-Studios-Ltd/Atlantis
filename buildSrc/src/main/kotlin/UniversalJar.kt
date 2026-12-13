import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Builds the universal jar of Atlantis, which runs on NeoForge and on Fabric. It holds the two loader jars unchanged,
 * and each loader loads only its own:
 *
 * - Fabric Loader reads the root `fabric.mod.json` (mod `<id>_universal`) and loads the nested Fabric jar from its
 *   `jars` list.
 * - NeoForge reads `FMLModType: LIBRARY` from the manifest, takes the jar as a library without mods, and loads the
 *   nested NeoForge jar from `META-INF/jarjar/metadata.json`.
 *
 * The classes of the Atlantis agent are in `META-INF/versions/<java>/`, and the manifest marks the jar as a
 * multi-release jar. The JVM finds them there for `-javaagent` and for a dynamic attach. NeoForge does not count classes
 * in `META-INF` as packages of the library, so no package is in two modules.
 */
abstract class UniversalJar : DefaultTask() {

    /**
     * The jar that the Fabric module builds.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val fabricJar: RegularFileProperty

    /**
     * The jar that the NeoForge module builds. The agent classes come from it.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val neoForgeJar: RegularFileProperty

    /**
     * The mod ID of Atlantis.
     */
    @get:Input
    abstract val modId: Property<String>

    /**
     * The display name of Atlantis.
     */
    @get:Input
    abstract val modName: Property<String>

    /**
     * The version of Atlantis.
     */
    @get:Input
    abstract val modVersion: Property<String>

    /**
     * The Minecraft version of the loader jars.
     */
    @get:Input
    abstract val minecraft: Property<String>

    /**
     * The Maven group of the loader jars, such as `de.waterdu.atlantis`.
     */
    @get:Input
    abstract val mavenGroup: Property<String>

    /**
     * The description of Atlantis.
     */
    @get:Input
    abstract val modDescription: Property<String>

    /**
     * The authors of Atlantis.
     */
    @get:Input
    abstract val authors: ListProperty<String>

    /**
     * The licence of Atlantis.
     */
    @get:Input
    abstract val license: Property<String>

    /**
     * The home page of Atlantis.
     */
    @get:Input
    abstract val homepage: Property<String>

    /**
     * The source repository of Atlantis.
     */
    @get:Input
    abstract val sources: Property<String>

    /**
     * The universal jar to write.
     */
    @get:OutputFile
    abstract val archiveFile: RegularFileProperty

    /**
     * Writes the universal jar, then checks its structure with [UniversalJars.verify].
     */
    @TaskAction
    fun build() {
        val spec = UniversalJars.Spec(
            id = modId.get(),
            name = modName.get(),
            version = modVersion.get(),
            minecraft = minecraft.get(),
            group = mavenGroup.get(),
            description = modDescription.get(),
            authors = authors.get(),
            license = license.get(),
            homepage = homepage.get(),
            sources = sources.get(),
        )
        val output = archiveFile.get().asFile
        UniversalJars.write(output, fabricJar.get().asFile, neoForgeJar.get().asFile, spec)

        val problems = UniversalJars.verify(output, spec)
        if (problems.isNotEmpty()) {
            throw GradleException("The universal jar $output is not valid:\n" + problems.joinToString("\n") { "- $it" })
        }
    }
}

/**
 * Writes and checks the universal jar. [UniversalJar] uses it, and its tests call it directly.
 */
object UniversalJars {

    /**
     * The folder of the agent classes, in the loader jars.
     */
    const val AGENT_FOLDER = "de/waterdu/atlantis/agent/"

    /**
     * The agent classes that the universal jar must hold.
     */
    val AGENT_CLASSES = listOf("AtlantisAgent.class", "Attacher.class")

    /**
     * The custom value in the root `fabric.mod.json` that marks the universal jar. `FabricTridentHost` reads it.
     */
    const val UNIVERSAL_JAR_MARKER = "atlantis:universal_jar"

    private const val FABRIC_MOD_JSON = "fabric.mod.json"
    private const val NEOFORGE_MODS_TOML = "META-INF/neoforge.mods.toml"
    private const val JAR_JAR_METADATA = "META-INF/jarjar/metadata.json"
    private const val VERSIONS = "META-INF/versions/"
    private const val ICON = "atlantis.png"
    private const val CLASS_FILE_MAGIC = 0xCAFEBABE.toInt()
    private const val JAVA_VERSION_OFFSET = 44

    private val ENTRY_TIME = LocalDateTime.of(1980, 2, 1, 0, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /**
     * Describes Atlantis for the metadata of the universal jar.
     *
     * @property id the mod ID of Atlantis
     * @property name the display name
     * @property version the version of Atlantis
     * @property minecraft the Minecraft version of the loader jars
     * @property group the Maven group of the loader jars
     * @property description the description
     * @property authors the authors
     * @property license the licence
     * @property homepage the home page
     * @property sources the source repository
     */
    data class Spec(
        val id: String,
        val name: String,
        val version: String,
        val minecraft: String,
        val group: String,
        val description: String,
        val authors: List<String>,
        val license: String,
        val homepage: String,
        val sources: String,
    ) {

        /**
         * The Fabric mod ID and the module name of the universal jar. It is not [id], because the nested Fabric jar
         * has that ID.
         */
        val universalId: String get() = "${id}_universal"

        /**
         * The path of the nested Fabric jar.
         */
        val fabricEntry: String get() = "META-INF/jars/$id-fabric-$version+$minecraft.jar"

        /**
         * The path of the nested NeoForge jar.
         */
        val neoForgeEntry: String get() = "META-INF/jarjar/$id-neoforge-$version+$minecraft.jar"

        /**
         * The file name of the universal jar.
         */
        val fileName: String get() = "$id-$version+$minecraft.jar"
    }

    /**
     * Makes the root `fabric.mod.json`. The mod only holds the nested Fabric jar of Atlantis, which declares the
     * dependencies.
     *
     * @param spec the description of Atlantis
     * @return the JSON text
     */
    fun fabricModJson(spec: Spec): String = JsonOutput.prettyPrint(JsonOutput.toJson(linkedMapOf(
        "schemaVersion" to 1,
        "id" to spec.universalId,
        "version" to spec.version,
        "name" to "${spec.name} (universal jar)",
        "description" to "Holds the NeoForge and Fabric jars of ${spec.name}. Each loader loads its own jar.",
        "authors" to spec.authors,
        "contact" to linkedMapOf("homepage" to spec.homepage, "sources" to spec.sources),
        "license" to spec.license,
        "icon" to ICON,
        "environment" to "*",
        "jars" to listOf(linkedMapOf("file" to spec.fabricEntry)),
        "custom" to linkedMapOf(UNIVERSAL_JAR_MARKER to true),
    ))) + "\n"

    /**
     * Makes `META-INF/jarjar/metadata.json` in the format of NeoForge's jar-in-jar, with the same identifier and
     * version range that the NeoForge jar of Atlantis has on Maven.
     *
     * @param spec the description of Atlantis
     * @return the JSON text
     */
    fun jarJarMetadata(spec: Spec): String = JsonOutput.prettyPrint(JsonOutput.toJson(linkedMapOf(
        "jars" to listOf(linkedMapOf(
            "identifier" to linkedMapOf("group" to spec.group, "artifact" to "${spec.id}-neoforge"),
            "version" to linkedMapOf("range" to "[${spec.version},)", "artifactVersion" to spec.version),
            "path" to spec.neoForgeEntry,
            "isObfuscated" to false,
        )),
    ))) + "\n"

    /**
     * Makes the manifest of the universal jar.
     *
     * @param spec the description of Atlantis
     * @return the manifest
     */
    fun manifest(spec: Spec): Manifest = Manifest().apply {
        mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
        mainAttributes[Attributes.Name.MULTI_RELEASE] = "true"
        mainAttributes.putValue("FMLModType", "LIBRARY")
        mainAttributes.putValue("Automatic-Module-Name", spec.universalId)
        mainAttributes.putValue("Implementation-Title", spec.name)
        mainAttributes.putValue("Implementation-Version", spec.version)
        mainAttributes.putValue("Premain-Class", "de.waterdu.atlantis.agent.AtlantisAgent")
        mainAttributes.putValue("Agent-Class", "de.waterdu.atlantis.agent.AtlantisAgent")
        mainAttributes.putValue("Can-Redefine-Classes", "true")
        mainAttributes.putValue("Can-Retransform-Classes", "true")
    }

    /**
     * Writes the universal jar. The entries have a fixed time and order, so the same inputs give the same bytes.
     *
     * @param output the jar to write
     * @param fabricJar the jar of the Fabric module
     * @param neoForgeJar the jar of the NeoForge module, which gives the agent classes and the icon
     * @param spec the description of Atlantis
     * @throws GradleException if the NeoForge jar has no agent classes
     */
    fun write(output: File, fabricJar: File, neoForgeJar: File, spec: Spec) {
        val agent = sortedMapOf<String, ByteArray>()
        var icon: ByteArray? = null
        ZipFile(neoForgeJar).use { zip ->
            for (name in AGENT_CLASSES) {
                val entry = zip.getEntry(AGENT_FOLDER + name)
                    ?: throw GradleException("$neoForgeJar has no $AGENT_FOLDER$name")
                agent[name] = zip.getInputStream(entry).use { it.readBytes() }
            }
            icon = zip.getEntry(ICON)?.let { entry -> zip.getInputStream(entry).use { it.readBytes() } }
        }

        val release = agent.values.maxOf(::javaRelease)
        output.parentFile.mkdirs()
        JarOutputStream(output.outputStream().buffered()).use { jar ->
            fun put(name: String, bytes: ByteArray) {
                jar.putNextEntry(ZipEntry(name).apply { time = ENTRY_TIME })
                jar.write(bytes)
                jar.closeEntry()
            }

            put(JarFile.MANIFEST_NAME, ByteArrayOutputStream().also { manifest(spec).write(it) }.toByteArray())
            put(FABRIC_MOD_JSON, fabricModJson(spec).toByteArray())
            icon?.let { put(ICON, it) }
            put(JAR_JAR_METADATA, jarJarMetadata(spec).toByteArray())
            put(spec.neoForgeEntry, neoForgeJar.readBytes())
            put(spec.fabricEntry, fabricJar.readBytes())
            agent.forEach { (name, bytes) -> put("$VERSIONS$release/$AGENT_FOLDER$name", bytes) }
        }
    }

    /**
     * Checks the structure of a universal jar: the manifest entries, both metadata files, the nested jars and where
     * the classes are.
     *
     * @param jar the universal jar
     * @param spec the description of Atlantis
     * @return the problems found, or an empty list
     */
    fun verify(jar: File, spec: Spec): List<String> {
        val problems = mutableListOf<String>()
        JarFile(jar).use { zip ->
            val attributes = zip.manifest?.mainAttributes
            val expected = manifest(spec).mainAttributes
            for ((key, value) in expected) {
                if (key != Attributes.Name.MANIFEST_VERSION && attributes?.get(key) != value) {
                    problems += "The manifest has $key: ${attributes?.get(key)}, not $value"
                }
            }

            val names = zip.entries().asSequence().map(ZipEntry::getName).toList()
            if (NEOFORGE_MODS_TOML in names) {
                problems += "$NEOFORGE_MODS_TOML is at the root, so NeoForge would read the jar as a mod"
            }

            val fabric = zip.getEntry(FABRIC_MOD_JSON)?.let { entry -> zip.getInputStream(entry).use { JsonSlurper().parse(it) } } as? Map<*, *>
            if (fabric == null) {
                problems += "$FABRIC_MOD_JSON is missing"
            } else {
                if (fabric["id"] != spec.universalId) {
                    problems += "$FABRIC_MOD_JSON has the ID ${fabric["id"]}, not ${spec.universalId}"
                }
                if ((fabric["jars"] as? List<*>)?.map { (it as? Map<*, *>)?.get("file") } != listOf(spec.fabricEntry)) {
                    problems += "$FABRIC_MOD_JSON does not list exactly ${spec.fabricEntry}"
                }
                if ((fabric["custom"] as? Map<*, *>)?.get(UNIVERSAL_JAR_MARKER) != true) {
                    problems += "$FABRIC_MOD_JSON has no $UNIVERSAL_JAR_MARKER custom value"
                }
            }

            val jarJar = zip.getEntry(JAR_JAR_METADATA)?.let { entry -> zip.getInputStream(entry).use { JsonSlurper().parse(it) } } as? Map<*, *>
            val jarJarPaths = (jarJar?.get("jars") as? List<*>)?.map { (it as? Map<*, *>)?.get("path") }
            if (jarJarPaths != listOf(spec.neoForgeEntry)) {
                problems += "$JAR_JAR_METADATA does not list exactly ${spec.neoForgeEntry}"
            }

            problems += nestedProblems(zip, spec.fabricEntry, FABRIC_MOD_JSON)
            problems += nestedProblems(zip, spec.neoForgeEntry, NEOFORGE_MODS_TOML)

            val classes = names.filter { it.endsWith(".class") }
            val agentPattern = Regex("^${Regex.escape(VERSIONS)}\\d+/${Regex.escape(AGENT_FOLDER)}[^/]+\\.class$")
            classes.filterNot(agentPattern::matches).forEach { problems += "$it is a class outside the agent folder of $VERSIONS" }
            for (name in AGENT_CLASSES) {
                if (classes.none { it.endsWith("/$AGENT_FOLDER$name") }) {
                    problems += "The agent class $name is missing"
                }
            }
        }
        return problems
    }

    /**
     * Checks that a nested jar exists and holds the metadata file of its loader.
     *
     * @param zip the universal jar
     * @param entry the path of the nested jar
     * @param metadata the metadata file that the nested jar must hold
     * @return the problems found, or an empty list
     */
    private fun nestedProblems(zip: ZipFile, entry: String, metadata: String): List<String> {
        val nested = zip.getEntry(entry) ?: return listOf("The nested jar $entry is missing")
        val bytes = zip.getInputStream(nested).use { it.readBytes() }
        val names = ZipInputStream(bytes.inputStream()).use { input ->
            generateSequence { input.nextEntry }.map(ZipEntry::getName).toList()
        }
        return if (metadata in names) listOf() else listOf("The nested jar $entry has no $metadata")
    }

    /**
     * Reads the Java release of a class file from its major version.
     *
     * @param bytes the class file
     * @return the Java release, such as 21
     * @throws GradleException if the bytes are not a class file
     */
    private fun javaRelease(bytes: ByteArray): Int {
        val header = ByteBuffer.wrap(bytes)
        if (bytes.size < 8 || header.getInt(0) != CLASS_FILE_MAGIC) {
            throw GradleException("An agent class is not a class file")
        }
        return header.getShort(6).toInt() - JAVA_VERSION_OFFSET
    }
}
