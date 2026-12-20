package de.waterdu.atlantis.addon.gradle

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
     * The processed `addon.json`.
     */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val metadata: RegularFileProperty

    /**
     * The folder that holds `META-INF/atlantis/client-classes.txt`. The jar includes it.
     */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /**
     * Checks the client classes against `addon.json` and writes the list.
     *
     * @throws GradleException if `client` is `none` and the source set has classes, or if a client class declares a
     *     synced value
     */
    @TaskAction
    fun generate() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()

        val files = classFiles()
        val client = (JsonSlurper().parse(metadata.get().asFile) as? Map<*, *>)?.get(CLIENT) as? String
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

        val declarations = names.mapNotNull { name -> syncedDeclaration(files.getValue(name))?.let { method -> "The client class $name declares a synced value with Synced.$method." } }
        if (declarations.isNotEmpty()) {
            throw GradleException(declarations.joinToString("\n") + " Synced values must be declared in main.")
        }

        output.resolve(LIST).apply { parentFile.mkdirs() }.writeText(names.joinToString("") { "$it\n" })
    }

    /**
     * Finds the class files of the source set.
     *
     * @return each class file, by the binary name of its class
     */
    private fun classFiles(): Map<String, File> {
        val files = mutableMapOf<String, File>()
        classes.asFileTree.visit {
            val path = relativePath.pathString
            if (!isDirectory && path.endsWith(CLASS_SUFFIX) && name != MODULE_INFO && !path.startsWith(META_INF)) {
                files[path.removeSuffix(CLASS_SUFFIX).replace('/', '.')] = file
            }
        }
        return files
    }

    /**
     * Finds a call or a method reference that declares a synced value in a class file.
     *
     * @param file the class file
     * @return the name of the first method of `Synced` that the class calls or references to declare a value, or `null`
     *     if it uses none
     */
    private fun syncedDeclaration(file: File): String? {
        val node = ClassNode()
        ClassReader(file.readBytes()).accept(node, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        for (method in node.methods) {
            for (instruction in method.instructions) {
                val found = when (instruction) {
                    is MethodInsnNode -> instruction.name.takeIf { instruction.opcode == Opcodes.INVOKESTATIC && isDeclaration(instruction.owner, instruction.name) }
                    is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<Handle>().firstOrNull { isDeclaration(it.owner, it.name) }?.name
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
     * Tells if a method declares a synced value.
     *
     * @param owner the internal name of the class of the method
     * @param name the name of the method
     * @return `true` if the method is `Synced.perPlayer` or `Synced.global`
     */
    private fun isDeclaration(owner: String, name: String): Boolean = owner == SYNCED && name in SYNCED_DECLARATIONS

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

    private companion object {
        const val ADDON_JSON = "addon.json"
        const val CLIENT = "client"
        const val NONE = "none"
        const val LIST = "META-INF/atlantis/client-classes.txt"
        const val CLASS_SUFFIX = ".class"
        const val MODULE_INFO = "module-info.class"
        const val META_INF = "META-INF/"
        const val SYNCED = "de/waterdu/atlantis/network/Synced"
        const val SHOWN_NAMES = 5
        val SYNCED_DECLARATIONS = setOf("perPlayer", "global")
    }
}
