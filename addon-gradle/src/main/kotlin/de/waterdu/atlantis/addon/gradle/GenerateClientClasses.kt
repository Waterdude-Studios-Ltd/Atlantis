package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.network.internal.SyncedScan
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import java.io.File

/**
 * Writes `META-INF/atlantis/client-classes.txt`, the list of the classes of the addon's `client` source set, into
 * [outputDirectory]. The list has the binary name of each class, one on each line, in sorted order. Nested, anonymous
 * and Kotlin classes are on it too. A dedicated server does not scan or define a class of the list.
 *
 * The task writes no list if the source set has no classes, so that the jar of an addon without client code does not
 * change. It fails if the `client` value of `addon.json` is `none` (also when it is missing) and the source set has
 * classes, and if a client class declares a synced value, because a dedicated server does not have the class and the
 * schema hash reads only the synced values of `main`. It warns if `client` is not `none` and the source set has no
 * classes.
 *
 * It also fails for what Atlantis' annotation processors refuse in the `client` source set, because Kotlin code gets
 * no processor checks: `@Addon` and its `Setup`, `Teardown`, `Persist` and `Restore` methods, and classes that
 * implement `AddonMessage` or `AddonRequest` directly, and `@Addon.Client` methods that would never run: not static
 * (except the companion object method of a `@JvmStatic` pair) or not `()V`. It fails if the source set has more than
 * one static `@Addon.Client` method, because an addon has at most one client entry point, and if a class name breaks
 * the rule that Trident uses for the list, because Trident would skip the addon.
 *
 * It fails if a mixin config that `addon.json` lists has a client class in its `mixins` or `server` list. A dedicated
 * server does not have the class, so Mixin cannot apply it there, and a config with `"required": true` stops the
 * server. Client mixins go in the `client` list.
 *
 * It fails if a class of `main` names a type of `de.waterdu.atlantis.client`, such as `ClientMods`, because a dedicated
 * server never loads that package. `main` compiles against all of `atlantis-common`, so only this check refuses it.
 *
 * It fails if a class of `main` declares a synced value that Atlantis cannot read from the bytecode, such as one whose
 * name is not a constant, or if two declarations of one name differ. The check is [SyncedScan], the code that Atlantis
 * runs at the start of the addon, so both accept the same declarations.
 *
 * It fails if a client class reads a synced value with `get` or sets one with `set` ([SyncedServerCalls]), because both
 * use the server.
 *
 * It fails if a client class names a type of `net.fabricmc`, because NeoForge does not have it. Only the annotation
 * `@Environment`, with its `EnvType`, is allowed: the JVM ignores an annotation whose type is missing.
 *
 * `clientClasses`, the jar, each run and `addonReload` depend on this task, so the checks run before each of them.
 */
@DisableCachingByDefault(because = "Is cheaper than a cache lookup, and a cache hit would hide its warning")
abstract class GenerateClientClasses : DefaultTask() {

    /**
     * The class folders of the `client` source set, Kotlin's included.
     */
    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classes: ConfigurableFileCollection

    /**
     * The class folders of the `main` source set, Kotlin's included. No class in them may name the client package of
     * Atlantis.
     */
    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val mainClasses: ConfigurableFileCollection

    /**
     * The processed `addon.json`.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val metadata: RegularFileProperty

    /**
     * The processed resources of `main`, which hold the mixin configs that `addon.json` lists.
     */
    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resources: ConfigurableFileCollection

    /**
     * The folder that holds `META-INF/atlantis/client-classes.txt`. The jar includes it.
     */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /**
     * Checks the client classes against `addon.json` and writes the list.
     *
     * @throws GradleException if a class of `main` names the client package of Atlantis or declares a synced value that
     *     Atlantis cannot read, if `client` is `none` and the source set has classes, if a client class has an
     *     annotation or a message type that must be in `main`, if a mixin config lists a client class outside its
     *     `client` list, if a client class names a Fabric type, if a client class declares a synced value or calls
     *     `get` or `set` of one, or if the source set has more than one `@Addon.Client` method
     */
    @TaskAction
    fun generate() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()

        val mainFiles = classFiles(mainClasses)
        val clientApiUses = mainFiles.mapNotNull { (name, file) -> clientApiUse(name, file.readBytes()) }.sorted()
        if (clientApiUses.isNotEmpty()) {
            throw GradleException(clientApiUses.joinToString("\n"))
        }

        checkSyncedDeclarations(mainFiles)

        val files = classFiles(classes)
        val addon = JsonSlurper().parse(metadata.get().asFile) as? Map<*, *>
        val client = addon?.get(CLIENT) as? String
        if (files.isEmpty()) {
            if (client != null && client != NONE) {
                logger.warn("$ADDON_JSON sets $CLIENT to \"$client\", but the client source set has no classes. Put the client code in src/client/java or src/client/kotlin, or set $CLIENT to \"$NONE\".")
            }
            return
        }

        val names = files.keys.sorted()
        if (client == null || client == NONE) {
            val setting = if (client == null) "has no $CLIENT value, which means \"$NONE\"" else "sets $CLIENT to \"$NONE\""
            throw GradleException("$ADDON_JSON $setting, but the client source set has classes: ${summary(names)}. Set $CLIENT to \"optional\" or \"required\", or move the classes to main.")
        }

        val badNames = names.filterNot { isBinaryClassName(it) }
        if (badNames.isNotEmpty()) {
            throw GradleException(badNames.joinToString("\n") { "The client class $it has a name that Trident refuses: each part between the dots may hold only Java identifier characters and -. Rename it." })
        }

        val nodes = names.associateWith { name -> readClass(files.getValue(name)) }
        val staticClientMethods = names.flatMap { name -> annotatedClientMethods(name, nodes.getValue(name)).filter { it.isStatic }.map { it.signature } }.toSet()
        val refusals = names.flatMap { name -> mainOnlyElements(name, nodes.getValue(name)) + clientMethodShapes(name, nodes.getValue(name), staticClientMethods) + listOfNotNull(fabricUse(name, nodes.getValue(name))) + SyncedServerCalls.find(files.getValue(name).readBytes()) } +
            misplacedMixins(addon?.get(MIXINS), names.toSet())
        if (refusals.isNotEmpty()) {
            throw GradleException(refusals.joinToString("\n"))
        }

        val declarations = names.mapNotNull { name -> syncedDeclaration(nodes.getValue(name))?.let { method -> "The client class $name declares a synced value with Synced.$method." } }
        if (declarations.isNotEmpty()) {
            throw GradleException(declarations.joinToString("\n") + " Synced values must be declared in main.")
        }

        val entryPoints = staticClientMethods.map { it.first + "." + it.second }.sorted()
        if (entryPoints.size > 1) {
            throw GradleException("The client source set has more than one @Addon.Client method: ${entryPoints.joinToString()}. An addon has at most one.")
        }

        output.resolve(LIST).apply { parentFile.mkdirs() }.writeText(names.joinToString("") { "$it\n" })
    }

    /**
     * Checks the synced values that the classes of `main` declare, with the scan that Atlantis uses at runtime.
     *
     * @param files the class files of `main`, by the binary name of their class
     * @throws GradleException if Atlantis cannot read a declaration, or if two declarations of one name differ
     */
    private fun checkSyncedDeclarations(files: Map<String, File>) {
        val skipped = try {
            SyncedScan.scan({ files[it]?.readBytes() }, files.keys).skipped()
        } catch (e: SyncedScan.ScanException) {
            throw GradleException("${e.message}. Give each synced value of the addon its own name.", e)
        }

        if (skipped.isNotEmpty()) {
            throw GradleException(skipped.joinToString("\n") { "$it." } + "\n${SyncedScan.RULE}.")
        }
    }

    /**
     * Reads a class file.
     *
     * @param file the class file
     * @return the class, without debug information and frames
     */
    private fun readClass(file: File): ClassNode = ClassNode().also { ClassReader(file.readBytes()).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }

    /**
     * Finds what Atlantis' annotation processors refuse in the `client` source set: the `@Addon` annotation, its
     * lifecycle methods, and a direct implementation of `AddonMessage` or `AddonRequest`.
     *
     * @param name the binary name of the class
     * @param node the class
     * @return a message for each refused element, in the words of the processors
     */
    private fun mainOnlyElements(name: String, node: ClassNode): List<String> {
        val refusals = mutableListOf<String>()
        if (node.visibleAnnotations.orEmpty().any { it.desc == ADDON }) {
            refusals += "@Addon class $name is in the client source set. It must be in main."
        }

        val methods = node.methods.flatMap { method -> method.visibleAnnotations.orEmpty().mapNotNull { MAIN_ONLY_METHODS[it.desc] }.map { label -> label to method.name } }
        methods.distinct().forEach { (label, method) -> refusals += "@$label method $name.$method is in the client source set. It must be in main." }

        if (node.interfaces.any { it in MESSAGE_TYPES }) {
            refusals += "message $name is in the client source set. Messages must be in main."
        }

        return refusals
    }

    /**
     * Finds the client classes that a mixin config of the addon lists in its `mixins` or `server` list, where a
     * dedicated server would look for them. It skips a config that is missing or that is not a JSON object, because
     * Mixin reports it.
     *
     * @param configs the `mixins` value of `addon.json`: the paths of the mixin configs, relative to the resources
     * @param clientClasses the binary names of the client classes
     * @return a message for each client class in a wrong list
     */
    private fun misplacedMixins(configs: Any?, clientClasses: Set<String>): List<String> {
        val folder = metadata.get().asFile.parentFile
        return (configs as? List<*>).orEmpty().filterIsInstance<String>().flatMap { path ->
            val file = folder.resolve(path)
            val config = if (file.isFile) runCatching { JsonSlurper().parse(file) as? Map<*, *> }.getOrNull() else null
            val prefix = (config?.get(PACKAGE) as? String)?.takeIf { it.isNotEmpty() }?.let { "$it." }.orEmpty()
            SERVER_MIXIN_LISTS.flatMap { list ->
                (config?.get(list) as? List<*>).orEmpty().filterIsInstance<String>()
                    .map { prefix + it }
                    .filter { it in clientClasses }
                    .map { "The mixin config $path lists the client class $it in \"$list\". A dedicated server does not have it, so move it to \"$CLIENT\"." }
            }
        }
    }

    /**
     * Finds the `@Addon.Client` methods of a class.
     *
     * @param name the binary name of the class
     * @param node the class
     * @return the annotated methods
     */
    private fun annotatedClientMethods(name: String, node: ClassNode): List<ClientMethod> = node.methods
        .filter { method -> method.visibleAnnotations.orEmpty().any { it.desc == CLIENT_ENTRY_POINT } }
        .map { method -> ClientMethod(Triple(name, method.name, method.desc), (method.access and Opcodes.ACC_STATIC) != 0) }

    /**
     * Finds the `@Addon.Client` methods of a class that would never run, in the words of Atlantis' annotation
     * processor: a method that is not static, unless it is the method of a Kotlin companion object whose
     * `@JvmStatic` method is in the outer class, and a static method that is not `()V`.
     *
     * @param name the binary name of the class
     * @param node the class
     * @param staticMethods the class name, method name and descriptor of each static `@Addon.Client` method of the
     *     source set
     * @return a message for each method of the wrong shape
     */
    private fun clientMethodShapes(name: String, node: ClassNode, staticMethods: Set<Triple<String, String, String>>): List<String> =
        annotatedClientMethods(name, node).mapNotNull { method ->
            val (_, methodName, descriptor) = method.signature
            when {
                !method.isStatic && Triple(outerClass(node), methodName, descriptor) in staticMethods -> null
                !method.isStatic -> "client must be a static ()V method: $name.$methodName is not static. In Kotlin, add @JvmStatic to it."
                descriptor != NO_ARGUMENTS -> "client must be a static ()V method: $name.$methodName is $descriptor."
                else -> null
            }
        }

    /**
     * Gives the outer class of a nested class, from the class file, so that a companion object can have any name.
     *
     * @param node the class
     * @return the binary name of the outer class, or an empty string if the class is not a member of another class
     */
    private fun outerClass(node: ClassNode): String = node.innerClasses.firstOrNull { it.name == node.name }?.outerName.orEmpty().replace('/', '.')

    /**
     * Checks a class name with the rule that Trident uses for the list: each part between the dots is not empty and has
     * only Java identifier characters or `-` (for `package-info`).
     *
     * @param name the binary name of the class
     * @return `true` if Trident accepts the name
     */
    private fun isBinaryClassName(name: String): Boolean = name.split('.').all { part ->
        part.isNotEmpty() && part.codePoints().allMatch { it == '-'.code || Character.isJavaIdentifierPart(it) }
    }

    /**
     * An `@Addon.Client` method of a class.
     *
     * @property signature the class name, the method name and the descriptor
     * @property isStatic `true` if the method is static
     */
    private data class ClientMethod(val signature: Triple<String, String, String>, val isStatic: Boolean)

    /**
     * Finds the class files of class folders.
     *
     * @param folders the class folders
     * @return each class file, by the binary name of its class
     */
    private fun classFiles(folders: ConfigurableFileCollection): Map<String, File> {
        val files = mutableMapOf<String, File>()
        folders.asFileTree.visit {
            val path = relativePath.pathString
            if (!isDirectory && path.endsWith(CLASS_SUFFIX) && name != MODULE_INFO && !path.startsWith(META_INF)) {
                files[path.removeSuffix(CLASS_SUFFIX).replace('/', '.')] = file
            }
        }

        return files
    }

    /**
     * Finds a call or a method reference that declares a synced value in a class.
     *
     * @param node the class
     * @return the name of the first method of `Synced` that the class calls or references to declare a value, or `null`
     *     if it uses none
     */
    private fun syncedDeclaration(node: ClassNode): String? {
        for (method in node.methods) {
            for (instruction in method.instructions) {
                val found = when (instruction) {
                    is MethodInsnNode -> instruction.name.takeIf { instruction.opcode == Opcodes.INVOKESTATIC && SyncedScan.isDeclaration(instruction.owner, instruction.name) }
                    is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<Handle>().firstOrNull { SyncedScan.isDeclaration(it.owner, it.name) }?.name
                    else -> null
                }
                if (found != null) {
                    return found
                }
            }
        }

        return null
    }

    /**
     * Joins the first names of a list for a message.
     *
     * @param names the names
     * @return the first names, and the number of the others
     */
    private fun summary(names: List<String>): String {
        val shown = names.take(SHOWN_NAMES).joinToString()
        return if (names.size > SHOWN_NAMES) "$shown and ${names.size - SHOWN_NAMES} more" else shown
    }

    /**
     * Finds the types of the client package of Atlantis that a class of `main` names. Each type that a class names, in
     * a descriptor, a signature, an annotation or an instruction, is in a UTF-8 entry of its constant pool.
     *
     * @param name the binary name of the class
     * @param bytes the class file
     * @return a message that names the class and the types, or `null` if the class names none
     */
    private fun clientApiUse(name: String, bytes: ByteArray): String? {
        val types = typesIn(bytes, CLIENT_API_TYPE)
        return if (types.isEmpty()) null else "The main class $name names ${types.joinToString()}, which a dedicated server never loads. Move the code to src/client."
    }

    /**
     * Finds the Fabric types that a client class names outside `@Environment`. It writes the class again without that
     * annotation, and without Kotlin's metadata, which repeats names, and reads the constant pool of the result.
     *
     * @param name the binary name of the class
     * @param node the class
     * @return a message that names the class and the types, or `null` if the class names none
     */
    private fun fabricUse(name: String, node: ClassNode): String? {
        val copy = ClassNode().also(node::accept)
        val annotations = listOf(copy.visibleAnnotations, copy.invisibleAnnotations) +
            copy.fields.flatMap { listOf(it.visibleAnnotations, it.invisibleAnnotations) } +
            copy.methods.flatMap { listOf(it.visibleAnnotations, it.invisibleAnnotations) }
        annotations.filterNotNull().forEach { list -> list.removeAll { it.desc in IGNORED_ANNOTATIONS } }

        val types = typesIn(ClassWriter(0).also(copy::accept).toByteArray(), FABRIC_TYPE)
        return if (types.isEmpty()) null else "The client class $name names ${types.joinToString()}, which NeoForge does not have. Client code may name Fabric types only in the annotation @Environment."
    }

    /**
     * Finds the types of a package that a class names, in its constant pool.
     *
     * @param bytes the class file
     * @param type matches the internal name of each type of the package
     * @return the binary names of the types, sorted
     */
    private fun typesIn(bytes: ByteArray, type: Regex): Set<String> {
        val reader = ClassReader(bytes)
        val types = sortedSetOf<String>()
        for (index in 1 until reader.itemCount) {
            val offset = reader.getItem(index)
            if (offset <= 0 || bytes[offset - 1].toInt() != UTF8_TAG) {
                continue
            }

            val text = String(bytes, offset + 2, reader.readUnsignedShort(offset), Charsets.ISO_8859_1)
            type.findAll(text).forEach { types += it.value.replace('/', '.') }
        }

        return types
    }

    private companion object {
        const val ADDON_JSON = "addon.json"
        const val CLIENT = "client"
        const val NONE = "none"
        const val MIXINS = "mixins"
        const val PACKAGE = "package"
        const val LIST = "META-INF/atlantis/client-classes.txt"
        const val CLASS_SUFFIX = ".class"
        const val MODULE_INFO = "module-info.class"
        const val META_INF = "META-INF/"
        const val SHOWN_NAMES = 5
        const val ADDON = "Lde/waterdu/atlantis/trident/Addon;"
        const val CLIENT_ENTRY_POINT = "Lde/waterdu/atlantis/trident/Addon\$Client;"
        const val NO_ARGUMENTS = "()V"
        val SERVER_MIXIN_LISTS = listOf("mixins", "server")
        val MAIN_ONLY_METHODS = listOf("Setup", "Teardown", "Persist", "Restore").associateBy { "Lde/waterdu/atlantis/trident/Addon\$$it;" }.mapValues { "Addon.${it.value}" }
        val MESSAGE_TYPES = setOf("de/waterdu/atlantis/network/AddonMessage", "de/waterdu/atlantis/network/AddonRequest")
        const val UTF8_TAG = 1
        val FABRIC_TYPE = Regex("net/fabricmc/[A-Za-z0-9_$/]+")
        val IGNORED_ANNOTATIONS = setOf("Lnet/fabricmc/api/Environment;", "Lkotlin/Metadata;")
        val CLIENT_API_TYPE = Regex("de/waterdu/atlantis/client/[A-Za-z0-9_$/]+")
    }
}
