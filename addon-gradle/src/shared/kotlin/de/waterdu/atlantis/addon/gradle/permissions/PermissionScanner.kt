package de.waterdu.atlantis.addon.gradle.permissions

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.SourceInterpreter
import org.objectweb.asm.tree.analysis.SourceValue
import java.util.TreeMap

/**
 * Finds the permission nodes that compiled classes check, and the methods marked with `@DynamicPermissions`.
 *
 * A check site is a call of a method with one of the names in [CHECK_NAMES], on any class, that has a `String`
 * parameter followed by a `PermissionDefault` parameter, such as `Permissions.check(source, node, default)` or
 * `CommandUtils.requires(node, default)`. A call of `hasPermission(String)` or `permission(String)` on a known owner is
 * a check site without a default. A node passed as a constant (`LDC`, which Java constants and Kotlin `const val` compile to) is recorded with
 * the default, if the default is a `PermissionDefault` constant. A node that comes from a parameter of the calling
 * method is a forwarding wrapper and is skipped. Any other node is a dynamic site, which [Result.dynamic] reports.
 */
class PermissionScanner {

    private val nodes = TreeMap<String, NodeEntry>()
    private val providers = mutableListOf<Provider>()
    private val dynamic = mutableListOf<String>()
    private val errors = mutableListOf<String>()

    /**
     * Scans one class file.
     *
     * @param bytes the bytes of the class file
     */
    fun scan(bytes: ByteArray) {
        val node = ClassNode()
        ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES)
        val className = node.name.replace('/', '.')
        for (method in node.methods) {
            scanProvider(className, method)
            if (method.instructions.any { it is MethodInsnNode && siteOf(it) != null }) {
                scanMethod(node, className, method)
            }
        }
    }

    /**
     * @return the nodes, providers, dynamic sites and errors of all scanned classes
     */
    fun result(): Result = Result(
        nodes.values.toList(),
        providers.sortedWith(compareBy({ it.className }, { it.method })),
        dynamic.sorted(),
        errors.toList(),
    )

    /**
     * Records the method if it is marked with `@DynamicPermissions`, after it checks the signature.
     */
    private fun scanProvider(className: String, method: MethodNode) {
        val annotation = (method.invisibleAnnotations.orEmpty() + method.visibleAnnotations.orEmpty()).firstOrNull { it.desc == DYNAMIC_PERMISSIONS } ?: return
        val location = "$className#${method.name}"
        if (method.access and Opcodes.ACC_STATIC == 0) {
            errors += "$location is marked with @DynamicPermissions but is not static. In Kotlin, add @JvmStatic or move it to the top level."
            return
        }

        val type = Type.getMethodType(method.desc)
        if (type.argumentTypes.isNotEmpty() || type.returnType.descriptor !in PROVIDER_RETURN_TYPES) {
            errors += "$location is marked with @DynamicPermissions but does not take no parameters and return a Collection<String> or a Map<String, PermissionDefault>."
            return
        }

        providers += Provider(className, method.name, enumValue(annotation, "value") ?: DEFAULT_FALLBACK)
    }

    /**
     * Records the check sites of a method.
     */
    private fun scanMethod(owner: ClassNode, className: String, method: MethodNode) {
        val frames = try {
            Analyzer(SourceInterpreter()).analyze(owner.name, method)
        } catch (e: AnalyzerException) {
            errors += "Cannot analyze $className#${method.name}: ${e.message}"
            return
        }

        val parameterSlots = parameterSlots(method)
        for ((index, instruction) in method.instructions.withIndex()) {
            if (instruction !is MethodInsnNode) {
                continue
            }

            val site = siteOf(instruction) ?: continue
            val frame = frames[index] ?: continue
            val argumentCount = Type.getArgumentTypes(instruction.desc).size
            val firstArgument = frame.stackSize - argumentCount
            val location = location(owner, className, method, instruction)
            val nodeSource = frame.getStack(firstArgument + site.nodeIndex)
            val fallbackSource = site.fallbackIndex?.let { frame.getStack(firstArgument + it) }
            val constant = single(nodeSource)
            when {
                constant is LdcInsnNode && constant.cst is String -> record(constant.cst as String, fallbackSource?.let(::fallbackOf), location)
                constant is VarInsnNode && constant.opcode == Opcodes.ALOAD && constant.`var` < parameterSlots -> Unit
                else -> dynamic += "$location: the node is not a constant"
            }
        }
    }

    /**
     * Adds a constant node, and checks its syntax and that its default matches the other sites.
     */
    private fun record(node: String, fallback: String?, location: String) {
        if (!NODE.matches(node)) {
            errors += "$location checks the permission node '$node', which is not valid. Use lowercase segments of letters, digits, '_' and '-', joined by dots."
            return
        }

        val entry = nodes.getOrPut(node) { NodeEntry(node, null, sortedSetOf()) }
        entry.sites += location
        if (fallback == null) {
            return
        }

        if (entry.fallback != null && entry.fallback != fallback) {
            errors += "The permission node '$node' has the default ${entry.fallback} at one site and $fallback at $location. Use the same default at every site."
            return
        }

        nodes[node] = entry.copy(fallback = fallback)
    }

    /**
     * Finds where the node and the default are among the arguments of a call.
     *
     * @return the positions, or `null` if the call is not a check site
     */
    private fun siteOf(instruction: MethodInsnNode): Site? {
        if (instruction.name !in CHECK_NAMES) {
            return null
        }

        val arguments = Type.getArgumentTypes(instruction.desc)
        for (index in 0 until arguments.size - 1) {
            if (arguments[index].descriptor == STRING && arguments[index + 1].descriptor == PERMISSION_DEFAULT) {
                return Site(index, index + 1)
            }
        }

        if (instruction.name in SINGLE_NAMES && instruction.owner in SINGLE_OWNERS && arguments.isNotEmpty() && arguments.last().descriptor == STRING) {
            return Site(arguments.size - 1, null)
        }

        return null
    }

    /**
     * @return the name of the `PermissionDefault` constant that the value comes from, or `null` if it comes from
     *     something else, such as a field of another class that holds a default
     */
    private fun fallbackOf(value: SourceValue): String? {
        val instruction = single(value)
        val constant = instruction is FieldInsnNode && instruction.opcode == Opcodes.GETSTATIC && instruction.owner == PERMISSION_DEFAULT_NAME && instruction.desc == PERMISSION_DEFAULT
        return if (constant) (instruction as FieldInsnNode).name else null
    }

    /**
     * @return the only instruction that produces the value, or `null` if more than one can produce it
     */
    private fun single(value: SourceValue): AbstractInsnNode? = value.insns.singleOrNull()

    /**
     * @return the number of local variable slots that `this` and the parameters use
     */
    private fun parameterSlots(method: MethodNode): Int {
        val instance = if (method.access and Opcodes.ACC_STATIC == 0) 1 else 0
        return instance + Type.getArgumentTypes(method.desc).sumOf { it.size }
    }

    /**
     * @return `Class#method`, with the source file line if the class has line numbers
     */
    private fun location(owner: ClassNode, className: String, method: MethodNode, instruction: AbstractInsnNode): String {
        var previous = instruction.previous
        while (previous != null && previous !is LineNumberNode) {
            previous = previous.previous
        }

        val line = (previous as? LineNumberNode)?.line
        return if (line != null && owner.sourceFile != null) "$className#${method.name} (${owner.sourceFile}:$line)" else "$className#${method.name}"
    }

    /**
     * @return the name of the enum constant of the annotation value, or `null` if the value is not set
     */
    private fun enumValue(annotation: AnnotationNode, name: String): String? {
        val values = annotation.values ?: return null
        for (index in 0 until values.size - 1 step 2) {
            if (values[index] == name) {
                return (values[index + 1] as? Array<*>)?.getOrNull(1) as? String
            }
        }

        return null
    }

    /**
     * The positions of the node and the default among the arguments of a check site.
     */
    private data class Site(val nodeIndex: Int, val fallbackIndex: Int?)

    /**
     * A node and its sites.
     *
     * @property node the node
     * @property fallback the name of the `PermissionDefault` constant, or `null` if no site gives a constant default
     * @property sites where the node is checked
     */
    data class NodeEntry(val node: String, val fallback: String?, val sites: MutableSet<String>)

    /**
     * A method marked with `@DynamicPermissions`.
     *
     * @property className the binary name of the class
     * @property method the name of the method
     * @property fallback the name of the `PermissionDefault` constant of the annotation
     */
    data class Provider(val className: String, val method: String, val fallback: String)

    /**
     * The findings of a scan.
     *
     * @property nodes the constant nodes, sorted by name
     * @property providers the `@DynamicPermissions` methods
     * @property dynamic the check sites whose node is not a constant
     * @property errors the problems that must fail the build
     */
    data class Result(val nodes: List<NodeEntry>, val providers: List<Provider>, val dynamic: List<String>, val errors: List<String>)

    companion object {

        private const val STRING = "Ljava/lang/String;"
        private const val PERMISSION_DEFAULT_NAME = "de/waterdu/atlantis/permission/PermissionDefault"
        private const val PERMISSION_DEFAULT = "L$PERMISSION_DEFAULT_NAME;"
        private const val DYNAMIC_PERMISSIONS = "Lde/waterdu/atlantis/permission/DynamicPermissions;"
        private const val DEFAULT_FALLBACK = "GAMEMASTER"

        private val NODE = Regex("[a-z0-9_-]+(\\.[a-z0-9_-]+)+")
        /**
         * The names of the methods whose calls are check sites.
         */
        val CHECK_NAMES = setOf("check", "checkOffline", "hasPermission", "permission", "requires", "requiresPlayer", "sendToAllWithPerm", "declare", "reloadCommand")

        private val SINGLE_NAMES = setOf("hasPermission", "permission")
        private val SINGLE_OWNERS = setOf(
            "de/waterdu/atlantis/permission/Permissions",
            "de/waterdu/atlantis/util/entity/PlayerReference",
            "de/waterdu/atlantis/ext/player/PermissionsExt",
            "net/minecraft/world/entity/player/Player",
            "net/minecraft/server/level/ServerPlayer",
            "net/minecraft/commands/CommandSourceStack",
        )
        private val PROVIDER_RETURN_TYPES = setOf(
            "Ljava/util/Collection;",
            "Ljava/util/List;",
            "Ljava/util/Set;",
            "Ljava/util/SortedSet;",
            "Ljava/util/Map;",
            "Ljava/util/SortedMap;",
        )
    }
}
