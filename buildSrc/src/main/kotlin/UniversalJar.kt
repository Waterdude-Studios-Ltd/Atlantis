import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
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
import java.util.Locale
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Builds the universal jar of Atlantis, which runs on NeoForge and on Fabric. It holds the two loader jars, and each
 * loader loads only its own:
 *
 * - Fabric Loader reads the root `fabric.mod.json`, which is the metadata of the Fabric jar: the mod `<id>` with its
 *   entrypoints, mixin configs, access widener and dependencies. The nested Fabric jar holds the classes and the other
 *   resources. Its `fabric.mod.json` is a library entry of the kind that Loom makes for a nested jar that is not a mod,
 *   so mod lists hide it. The files that Fabric Loader and Atlantis read from the mod itself move to the root.
 * - NeoForge finds the FML locators at the root (`de/waterdu/atlantis/locator/` and their `META-INF/services` files),
 *   so it puts the jar in its service layer. The locators keep addon jars in the mods folder away from FML, and load
 *   the nested NeoForge jar, which is unchanged, from `META-INF/jarjar/metadata.json`. The manifest keeps
 *   `FMLModType: LIBRARY`, so FML reads the jar as a library without mods when the locators ask it to.
 *
 * The root holds no other classes. The locator package exists only here, so no other layer has it. The classes of the
 * Atlantis agent are in `META-INF/versions/<java>/`, and the manifest marks the jar as a multi-release jar. The JVM
 * finds them there for `-javaagent` and for a dynamic attach. NeoForge does not count classes in `META-INF` as
 * packages.
 */
abstract class UniversalJar : DefaultTask() {

    /**
     * The jar that the Fabric module builds. Its metadata becomes the root `fabric.mod.json`.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val fabricJar: RegularFileProperty

    /**
     * The jar that the NeoForge module builds. The agent classes and the icon come from it.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val neoForgeJar: RegularFileProperty

    /**
     * The jar of the FML locators that the NeoForge module builds. Its classes and service files go to the root.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val locatorJar: RegularFileProperty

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
        )
        val output = archiveFile.get().asFile
        UniversalJars.write(output, fabricJar.get().asFile, neoForgeJar.get().asFile, locatorJar.get().asFile, spec)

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
     * The folder of the FML locators, at the root of the universal jar. No other jar of Atlantis has this package.
     */
    const val LOCATOR_FOLDER = "de/waterdu/atlantis/locator/"

    /**
     * The service files of the FML locators. Each must name classes in [LOCATOR_FOLDER].
     */
    val LOCATOR_SERVICES = listOf(
        "META-INF/services/net.neoforged.neoforgespi.locating.IModFileCandidateLocator",
        "META-INF/services/net.neoforged.neoforgespi.locating.IDependencyLocator",
    )

    /**
     * The custom value in the root `fabric.mod.json` that marks Atlantis in the universal jar, whose own root holds no
     * classes. `FabricTridentHost` reads it.
     */
    const val UNIVERSAL_JAR_MARKER = "atlantis:universal_jar"

    /**
     * The custom value that Loom gives the library entry of a nested jar that is not a mod. Mod Menu shows such an
     * entry as a library, and hides libraries by default.
     */
    const val LOOM_GENERATED = "fabric-loom:generated"

    /**
     * The permission manifest, which Atlantis reads from each mod and keys by the mod ID.
     */
    const val PERMISSION_MANIFEST = "META-INF/atlantis/permissions.json"

    private const val FABRIC_MOD_JSON = "fabric.mod.json"
    private const val ACCESS_WIDENER = "accessWidener"
    private const val NEOFORGE_MODS_TOML = "META-INF/neoforge.mods.toml"
    private const val JAR_JAR_METADATA = "META-INF/jarjar/metadata.json"
    private const val VERSIONS = "META-INF/versions/"
    private const val ICON = "atlantis.png"
    private const val CLASS_FILE_MAGIC = 0xCAFEBABE.toInt()
    private const val JAVA_VERSION_OFFSET = 44
    private val MOD_KEYS = listOf("entrypoints", "mixins", ACCESS_WIDENER, "depends")

    private val ENTRY_TIME = LocalDateTime.of(1980, 2, 1, 0, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /**
     * Describes Atlantis for the metadata of the universal jar.
     *
     * @property id the mod ID of Atlantis
     * @property name the display name
     * @property version the version of Atlantis
     * @property minecraft the Minecraft version of the loader jars
     * @property group the Maven group of the loader jars
     */
    data class Spec(
        val id: String,
        val name: String,
        val version: String,
        val minecraft: String,
        val group: String,
    ) {

        /**
         * The module name of the universal jar on NeoForge. It is not [id], because the nested NeoForge jar has that
         * name.
         */
        val moduleName: String get() = "${id}_universal"

        /**
         * The ID of the library entry of the nested Fabric jar, made as Loom makes it: the Maven group and artifact,
         * with dots as underscores.
         */
        val fabricLibraryId: String get() = "${group}_$id-fabric".replace('.', '_').lowercase(Locale.ROOT)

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
     * Makes the root `fabric.mod.json` from the metadata of the Fabric jar. Only the nested jars and the marker
     * change: the mod holds the nested Fabric jar, and the custom value [UNIVERSAL_JAR_MARKER] is `true`.
     *
     * @param metadata the `fabric.mod.json` of the Fabric jar
     * @param spec the description of Atlantis
     * @return the JSON text
     */
    fun fabricModJson(metadata: Map<*, *>, spec: Spec): String {
        val root = LinkedHashMap<Any?, Any?>(metadata)
        root["jars"] = listOf(linkedMapOf("file" to spec.fabricEntry))
        root["custom"] = LinkedHashMap<Any?, Any?>(metadata["custom"] as? Map<*, *> ?: mapOf<Any?, Any?>()).apply {
            put(UNIVERSAL_JAR_MARKER, true)
        }
        return json(root)
    }

    /**
     * Makes the `fabric.mod.json` of the nested Fabric jar: a library entry as Loom makes it, with the nested jars of
     * the Fabric jar, and Atlantis as its parent in Mod Menu.
     *
     * @param metadata the `fabric.mod.json` of the Fabric jar
     * @param spec the description of Atlantis
     * @return the JSON text
     */
    fun fabricLibraryJson(metadata: Map<*, *>, spec: Spec): String {
        val library = linkedMapOf<String, Any?>(
            "schemaVersion" to 1,
            "id" to spec.fabricLibraryId,
            "version" to spec.version,
            "name" to "${spec.id}-fabric",
        )
        (metadata["jars"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { library["jars"] = it }
        library["custom"] = linkedMapOf(LOOM_GENERATED to true, "modmenu" to linkedMapOf("parent" to spec.id))
        return json(library)
    }

    /**
     * Lists the files that must be at the root of the mod, because Fabric Loader or Atlantis reads them from the mod
     * and not from the class path: the access widener and the permission manifest.
     *
     * @param metadata the `fabric.mod.json` of the Fabric jar
     * @return the paths of the files
     */
    fun rootFiles(metadata: Map<*, *>): List<String> = listOfNotNull(metadata[ACCESS_WIDENER] as? String, PERMISSION_MANIFEST)

    /**
     * Makes `META-INF/jarjar/metadata.json` in the format of NeoForge's jar-in-jar, with the same identifier and
     * version range that the NeoForge jar of Atlantis has on Maven.
     *
     * @param spec the description of Atlantis
     * @return the JSON text
     */
    fun jarJarMetadata(spec: Spec): String = json(linkedMapOf(
        "jars" to listOf(linkedMapOf(
            "identifier" to linkedMapOf("group" to spec.group, "artifact" to "${spec.id}-neoforge"),
            "version" to linkedMapOf("range" to "[${spec.version},)", "artifactVersion" to spec.version),
            "path" to spec.neoForgeEntry,
            "isObfuscated" to false,
        )),
    ))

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
        mainAttributes.putValue("Automatic-Module-Name", spec.moduleName)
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
     * @param fabricJar the jar of the Fabric module, which gives the root `fabric.mod.json` and the nested Fabric jar
     * @param neoForgeJar the jar of the NeoForge module, which gives the agent classes and the icon
     * @param locatorJar the jar of the FML locators, whose classes and service files go to the root
     * @param spec the description of Atlantis
     * @throws GradleException if the NeoForge jar has no agent classes, the Fabric jar has no `fabric.mod.json`, or the
     *     locator jar lacks a service file or holds a file outside the locator folder and the service files
     */
    fun write(output: File, fabricJar: File, neoForgeJar: File, locatorJar: File, spec: Spec) {
        val neoForge = entries(neoForgeJar.readBytes())
        val agent = AGENT_CLASSES.associateWith { name ->
            neoForge[AGENT_FOLDER + name] ?: throw GradleException("$neoForgeJar has no $AGENT_FOLDER$name")
        }
        val release = agent.values.maxOf(::javaRelease)
        val locators = locatorEntries(locatorJar)

        val fabric = entries(fabricJar.readBytes())
        val metadata = fabric[FABRIC_MOD_JSON]?.let { JsonSlurper().parse(it) as? Map<*, *> }
            ?: throw GradleException("$fabricJar has no $FABRIC_MOD_JSON")
        val moved = rootFiles(metadata).filter { it in fabric }
        val library = fabric.filterKeys { it !in moved } + (FABRIC_MOD_JSON to fabricLibraryJson(metadata, spec).toByteArray())

        output.parentFile.mkdirs()
        JarOutputStream(output.outputStream().buffered()).use { jar ->
            fun put(name: String, bytes: ByteArray) {
                jar.putNextEntry(ZipEntry(name).apply { time = ENTRY_TIME })
                jar.write(bytes)
                jar.closeEntry()
            }

            put(JarFile.MANIFEST_NAME, ByteArrayOutputStream().also { manifest(spec).write(it) }.toByteArray())
            put(FABRIC_MOD_JSON, fabricModJson(metadata, spec).toByteArray())
            neoForge[ICON]?.let { put(ICON, it) }
            moved.forEach { put(it, fabric.getValue(it)) }
            locators.forEach { (name, bytes) -> put(name, bytes) }
            put(JAR_JAR_METADATA, jarJarMetadata(spec).toByteArray())
            put(spec.neoForgeEntry, neoForgeJar.readBytes())
            put(spec.fabricEntry, zip(library))
            agent.forEach { (name, bytes) -> put("$VERSIONS$release/$AGENT_FOLDER$name", bytes) }
        }
    }

    /**
     * Checks the structure of a universal jar: the manifest entries, the metadata files, the nested jars and where the
     * classes are.
     *
     * @param jar the universal jar
     * @param spec the description of Atlantis
     * @return the problems found, or an empty list
     */
    fun verify(jar: File, spec: Spec): List<String> {
        val problems = mutableListOf<String>()
        val attributes = JarFile(jar).use { it.manifest?.mainAttributes }
        for ((key, value) in manifest(spec).mainAttributes) {
            if (key != Attributes.Name.MANIFEST_VERSION && attributes?.get(key) != value) {
                problems += "The manifest has $key: ${attributes?.get(key)}, not $value"
            }
        }

        val root = entries(jar.readBytes())
        if (NEOFORGE_MODS_TOML in root) {
            problems += "$NEOFORGE_MODS_TOML is at the root, so NeoForge would read the jar as a mod"
        }

        val library = root[spec.fabricEntry]?.let(::entries)
        if (library == null) {
            problems += "The nested jar ${spec.fabricEntry} is missing"
        }

        val metadata = root[FABRIC_MOD_JSON]?.let { JsonSlurper().parse(it) as? Map<*, *> }
        if (metadata == null) {
            problems += "$FABRIC_MOD_JSON is missing"
        } else {
            problems += modProblems(metadata, root, library.orEmpty(), spec)
        }

        if (library != null) {
            problems += libraryProblems(library, spec)
        }

        val jarJar = root[JAR_JAR_METADATA]?.let { JsonSlurper().parse(it) as? Map<*, *> }
        val jarJarPaths = (jarJar?.get("jars") as? List<*>)?.map { (it as? Map<*, *>)?.get("path") }
        if (jarJarPaths != listOf(spec.neoForgeEntry)) {
            problems += "$JAR_JAR_METADATA does not list exactly ${spec.neoForgeEntry}"
        }

        val neoForge = root[spec.neoForgeEntry]?.let(::entries)
        if (neoForge == null) {
            problems += "The nested jar ${spec.neoForgeEntry} is missing"
        } else if (NEOFORGE_MODS_TOML !in neoForge) {
            problems += "The nested jar ${spec.neoForgeEntry} has no $NEOFORGE_MODS_TOML"
        }
        neoForge.orEmpty().keys.filter { it.startsWith(LOCATOR_FOLDER) }.forEach {
            problems += "The nested jar ${spec.neoForgeEntry} holds $it, so the locator package would be in two layers"
        }

        val classes = root.keys.filter { it.endsWith(".class") }
        val agentPattern = Regex("^${Regex.escape(VERSIONS)}\\d+/${Regex.escape(AGENT_FOLDER)}[^/]+\\.class$")
        classes.filterNot { agentPattern.matches(it) || it.startsWith(LOCATOR_FOLDER) }.forEach {
            problems += "$it is a class outside the agent folder of $VERSIONS and the locator folder $LOCATOR_FOLDER"
        }
        for (name in AGENT_CLASSES) {
            if (classes.none { it.endsWith("/$AGENT_FOLDER$name") }) {
                problems += "The agent class $name is missing"
            }
        }
        problems += locatorProblems(root)
        return problems
    }

    /**
     * Checks the FML locators at the root: each service file exists and names classes that the root holds.
     *
     * @param root the entries of the universal jar
     * @return the problems found, or an empty list
     */
    private fun locatorProblems(root: Map<String, ByteArray>): List<String> {
        val problems = mutableListOf<String>()
        for (service in LOCATOR_SERVICES) {
            val names = root[service]?.let(::serviceNames)
            if (names.isNullOrEmpty()) {
                problems += "The service file $service is missing or empty"
                continue
            }

            names.map { it.replace('.', '/') + ".class" }
                .filterNot { it.startsWith(LOCATOR_FOLDER) && it in root }
                .forEach { problems += "$service names $it, which is not a class in $LOCATOR_FOLDER" }
        }
        return problems
    }

    /**
     * Reads the classes and service files of the locator jar, sorted by name. Folders and the manifest are left out.
     *
     * @param locatorJar the jar of the FML locators
     * @return the entries for the root of the universal jar
     * @throws GradleException if a service file is missing, or the jar holds another file
     */
    private fun locatorEntries(locatorJar: File): Map<String, ByteArray> {
        val entries = entries(locatorJar.readBytes()).filterKeys { !it.endsWith("/") && it != JarFile.MANIFEST_NAME }
        LOCATOR_SERVICES.filterNot { it in entries }.forEach { throw GradleException("$locatorJar has no $it") }
        entries.keys.filterNot { it.startsWith(LOCATOR_FOLDER) || it in LOCATOR_SERVICES }.forEach {
            throw GradleException("$locatorJar holds $it, which is neither in $LOCATOR_FOLDER nor a locator service file")
        }
        return entries.toSortedMap()
    }

    /**
     * Reads the class names of a service file, without comments and blank lines.
     *
     * @param bytes the service file
     * @return the class names
     */
    private fun serviceNames(bytes: ByteArray): List<String> = String(bytes).lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }

    /**
     * Checks the root `fabric.mod.json` and the files that must be next to it.
     *
     * @param metadata the root `fabric.mod.json`
     * @param root the entries of the universal jar
     * @param library the entries of the nested Fabric jar
     * @param spec the description of Atlantis
     * @return the problems found, or an empty list
     */
    private fun modProblems(metadata: Map<*, *>, root: Map<String, ByteArray>, library: Map<String, ByteArray>, spec: Spec): List<String> {
        val problems = mutableListOf<String>()
        if (metadata["id"] != spec.id) {
            problems += "$FABRIC_MOD_JSON has the ID ${metadata["id"]}, not ${spec.id}"
        }
        if ((metadata["jars"] as? List<*>)?.map { (it as? Map<*, *>)?.get("file") } != listOf(spec.fabricEntry)) {
            problems += "$FABRIC_MOD_JSON does not list exactly ${spec.fabricEntry}"
        }
        if ((metadata["custom"] as? Map<*, *>)?.get(UNIVERSAL_JAR_MARKER) != true) {
            problems += "$FABRIC_MOD_JSON has no $UNIVERSAL_JAR_MARKER custom value"
        }

        val accessWidener = metadata[ACCESS_WIDENER] as? String
        if (accessWidener != null && accessWidener !in root) {
            problems += "The access widener $accessWidener is not at the root, where Fabric Loader reads it"
        }
        rootFiles(metadata).filter { it in library }.forEach { problems += "$it is in the nested Fabric jar, not at the root" }
        return problems
    }

    /**
     * Checks the nested Fabric jar: its library entry and its own nested jars.
     *
     * @param library the entries of the nested Fabric jar
     * @param spec the description of Atlantis
     * @return the problems found, or an empty list
     */
    private fun libraryProblems(library: Map<String, ByteArray>, spec: Spec): List<String> {
        val metadata = library[FABRIC_MOD_JSON]?.let { JsonSlurper().parse(it) as? Map<*, *> }
            ?: return listOf("The nested jar ${spec.fabricEntry} has no $FABRIC_MOD_JSON")
        val problems = mutableListOf<String>()
        if (metadata["id"] != spec.fabricLibraryId) {
            problems += "The nested jar ${spec.fabricEntry} has the ID ${metadata["id"]}, not ${spec.fabricLibraryId}"
        }
        if ((metadata["custom"] as? Map<*, *>)?.get(LOOM_GENERATED) != true) {
            problems += "The nested jar ${spec.fabricEntry} has no $LOOM_GENERATED custom value"
        }
        MOD_KEYS.filter { it in metadata }.forEach { problems += "The nested jar ${spec.fabricEntry} declares $it, which only the root may declare" }
        (metadata["jars"] as? List<*>).orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.get("file") as? String }
            .filterNot { it in library }
            .forEach { problems += "The nested jar ${spec.fabricEntry} lists $it, which it does not hold" }
        return problems
    }

    /**
     * Reads the entries of a jar in their order.
     *
     * @param bytes the jar
     * @return the contents of the entries by name
     */
    private fun entries(bytes: ByteArray): Map<String, ByteArray> = ZipInputStream(bytes.inputStream()).use { input ->
        val entries = linkedMapOf<String, ByteArray>()
        generateSequence { input.nextEntry }.forEach { entries[it.name] = input.readBytes() }
        entries
    }

    /**
     * Writes entries to a jar, in their order and with a fixed time.
     *
     * @param entries the contents of the entries by name
     * @return the jar
     */
    private fun zip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (name, content) ->
                output.putNextEntry(ZipEntry(name).apply { time = ENTRY_TIME })
                output.write(content)
                output.closeEntry()
            }
        }
    }.toByteArray()

    /**
     * Writes JSON text with indents and a final line break.
     *
     * @param value the maps, lists and values to write
     * @return the JSON text
     */
    private fun json(value: Any): String = JsonOutput.prettyPrint(JsonOutput.toJson(value)) + "\n"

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
