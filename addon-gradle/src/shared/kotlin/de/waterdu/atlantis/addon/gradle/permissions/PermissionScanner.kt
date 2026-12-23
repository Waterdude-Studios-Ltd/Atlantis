package de.waterdu.atlantis.addon.gradle.permissions

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LineNumberNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.VarInsnNode
import org.objectweb.asm.tree.analysis.Analyzer
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.Frame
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
 * the default, if the default is a `PermissionDefault` constant. A constant in a local variable counts too. A node that
 * comes from a parameter of the calling method is a forwarding wrapper and is skipped. Any other node is a dynamic site,
 * which [Result.dynamic] reports.
 *
 * In the body of a lambda, a value that the lambda captures is followed to the method that makes the lambda, so the rules
 * above hold for that method. A node that the lambda gets when it is called is a dynamic site. So is a constant that a
 * local function of Kotlin captures, because the compiler passes it as a parameter: write the constant in the function, or
 * make it a `const val`.
 */
class PermissionScanner {

    private val nodes = TreeMap<String, NodeEntry>()
    private val providers = mutableListOf<Provider>()
    private val dynamic = mutableListOf<String>()
    private val errors = mutableListOf<String>()

    /**
     * Scans one class file. A failure of the scan is an error of the result, so that the scan goes on with the next class.
     *
     * @param bytes the bytes of the class file
     * @param file the path of the class file, which names the class in the error if the file cannot be read
     * @throws IllegalStateException if the JVM fails, for example without memory. The message names the class.
     */
    fun scan(bytes: ByteArray, file: String = "a class file") {
        val node = ClassNode()
        try {
            scan(node, bytes)
        } catch (e: Throwable) {
            val message = "Cannot scan ${node.name?.replace('/', '.') ?: file} for permission checks: $e"
            if (e !is Exception && e !is StackOverflowError) {
                throw IllegalStateException(message, e)
            }

            errors += message
        }
    }

    /**
     * Scans one class file.
     *
     * @param node the empty class to read the file into
     * @param bytes the bytes of the class file
     */
    private fun scan(node: ClassNode, bytes: ByteArray) {
        ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES)
        val className = node.name.replace('/', '.')
        for (method in node.methods) {
            scanProvider(className, method)
        }

        if (node.methods.any { method -> method.instructions.any { it is MethodInsnNode && siteOf(it) != null } }) {
            scanSites(node, className)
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
     * Records the check sites of a class.
     */
    private fun scanSites(owner: ClassNode, className: String) {
        val scope = ClassScope(owner)
        for (method in owner.methods) {
            val sites = method.instructions.filterIsInstance<MethodInsnNode>().mapNotNull { call -> siteOf(call)?.let { call to it } }
            if (sites.isEmpty()) {
                continue
            }

            try {
                for ((call, site) in sites) {
                    val frame = scope.frames(method)[method.instructions.indexOf(call)] ?: continue
                    val firstArgument = frame.stackSize - Type.getArgumentTypes(call.desc).size
                    val node = scope.origin(method, frame.getStack(firstArgument + site.nodeIndex))
                    val fallback = site.fallbackIndex?.let { scope.origin(method, frame.getStack(firstArgument + it)) }
                    val location = location(owner, className, method, call)
                    scope.follow(method, node, fallback).forEach { (source, default) -> recordSite(source, default, location) }
                }
            } catch (e: AnalyzerException) {
                errors += "Cannot analyze $className#${method.name}: ${e.message}"
            }
        }
    }

    /**
     * Records a check site by the origin of its node: a constant, a parameter of a wrapper, or a dynamic site.
     */
    private fun recordSite(node: Origin, fallback: Origin?, location: String) {
        val constant = ((node as? Origin.Value)?.instruction as? LdcInsnNode)?.cst as? String
        when {
            constant != null -> record(constant, fallback?.let(::fallbackOf), location)
            node is Origin.Parameter -> Unit
            else -> dynamic += "$location: the node is not a constant"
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
    private fun fallbackOf(origin: Origin): String? {
        val instruction = (origin as? Origin.Value)?.instruction as? FieldInsnNode ?: return null
        val constant = instruction.opcode == Opcodes.GETSTATIC && instruction.owner == PERMISSION_DEFAULT_NAME && instruction.desc == PERMISSION_DEFAULT
        return if (constant) instruction.name else null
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
     * Where a value comes from.
     */
    private sealed interface Origin {

        /**
         * The value of one instruction.
         *
         * @property instruction the instruction that makes the value
         */
        data class Value(val instruction: AbstractInsnNode) : Origin

        /**
         * A parameter of the method.
         *
         * @property slot the local variable slot of the parameter
         */
        data class Parameter(val slot: Int) : Origin

        /**
         * More than one possible value, or a value that a lambda gets when it is called.
         */
        data object Unknown : Origin
    }

    /**
     * Follows the values in the methods of one class.
     *
     * @param owner the class
     */
    private class ClassScope(private val owner: ClassNode) {

        private val frames = mutableMapOf<MethodNode, Array<Frame<SourceValue>?>>()
        private val creators: Map<String, List<Creator>> by lazy(::findCreators)

        /**
         * Gives the frames of a method, with the instructions that make each value.
         *
         * @param method the method
         * @return the frame before each instruction, or `null` for code that never runs
         * @throws AnalyzerException if the method cannot be analyzed
         */
        fun frames(method: MethodNode): Array<Frame<SourceValue>?> =
            frames.getOrPut(method) { Analyzer(SourceInterpreter()).analyze(owner.name, method) }

        /**
         * Finds the origin of a value in its method. It follows a local variable to the only value that is stored in it,
         * and gives [Origin.Unknown] if that leads back to the same variable.
         *
         * @param method the method
         * @param value the value
         * @return the origin
         */
        fun origin(method: MethodNode, value: SourceValue): Origin {
            val parameters = parameterSlots(method)
            val visited = mutableSetOf<AbstractInsnNode>()
            var current = value
            while (true) {
                val instruction = current.insns.singleOrNull() ?: return Origin.Unknown
                if (instruction !is VarInsnNode) {
                    return Origin.Value(instruction)
                }

                if (instruction.opcode == Opcodes.ALOAD && instruction.`var` < parameters) {
                    return Origin.Parameter(instruction.`var`)
                }

                if (!visited.add(instruction)) {
                    return Origin.Unknown
                }

                val frame = frames(method)[method.instructions.indexOf(instruction)] ?: return Origin.Unknown
                current = if (instruction.opcode == Opcodes.ASTORE) frame.getStack(frame.stackSize - 1) else frame.getLocal(instruction.`var`)
            }
        }

        /**
         * Follows the node and the default of a check site out of the lambdas that capture them. Lambdas can make each
         * other or themselves, as a Kotlin local function that passes itself on does, so it visits each pair of origins
         * only once. If no method outside gives the values, they are [Origin.Unknown].
         *
         * @param method the method of the origins
         * @param node the origin of the node
         * @param fallback the origin of the default, or `null` if the site has none
         * @return the different pairs of origins in the methods that make the lambdas, at least one
         */
        fun follow(method: MethodNode, node: Origin, fallback: Origin?): Set<Pair<Origin, Origin?>> {
            val found = linkedSetOf<Pair<Origin, Origin?>>()
            val first = Captured(method, node, fallback)
            val visited = hashSetOf(first)
            val open = ArrayDeque(listOf(first))
            while (open.isNotEmpty()) {
                val site = open.removeFirst()
                if (!isLambda(site.method) || site.node !is Origin.Parameter && site.fallback !is Origin.Parameter) {
                    found += site.node to site.fallback
                    continue
                }

                for (place in creators[site.method.name + site.method.desc].orEmpty()) {
                    val outer = Captured(place.method, captured(site.method, site.node, place), site.fallback?.let { captured(site.method, it, place) })
                    if (visited.add(outer)) {
                        open += outer
                    }
                }
            }

            return found.ifEmpty { setOf(outside(node) to fallback?.let(::outside)) }
        }

        /**
         * Finds the origin of a value of a lambda in the method that makes the lambda.
         *
         * @param lambda the method of the lambda body
         * @param origin the origin in the lambda body
         * @param place the place that makes the lambda
         * @return the origin in the method of [place]
         */
        private fun captured(lambda: MethodNode, origin: Origin, place: Creator): Origin {
            if (origin !is Origin.Parameter) {
                return origin
            }

            val index = parameterIndex(lambda, origin.slot)
            val count = Type.getArgumentTypes(place.instruction.desc).size
            if (index >= count) {
                return Origin.Unknown
            }

            val frame = frames(place.method)[place.method.instructions.indexOf(place.instruction)] ?: return Origin.Unknown
            return origin(place.method, frame.getStack(frame.stackSize - count + index))
        }

        /**
         * @return the origin of a value of a lambda that no method of the class makes
         */
        private fun outside(origin: Origin): Origin = if (origin is Origin.Parameter) Origin.Unknown else origin

        /**
         * @return whether the method is the body of a lambda, by the names that the Java and Kotlin compilers give:
         *     `lambda$name$0` and `name$lambda$0`
         */
        private fun isLambda(method: MethodNode): Boolean = LAMBDA in method.name

        /**
         * @return the places that make each lambda of the class, by the name and descriptor of its body
         */
        private fun findCreators(): Map<String, List<Creator>> = owner.methods.flatMap { method ->
            method.instructions.filterIsInstance<InvokeDynamicInsnNode>().flatMap { instruction ->
                instruction.bsmArgs.filterIsInstance<Handle>().filter { it.owner == owner.name }.map { it.name + it.desc to Creator(method, instruction) }
            }
        }.groupBy({ it.first }, { it.second })

        /**
         * @return the position of the parameter in a slot, where `this` counts as the first one
         */
        private fun parameterIndex(method: MethodNode, slot: Int): Int {
            var index = 0
            var next = 0
            val sizes = List(instanceSlots(method)) { 1 } + Type.getArgumentTypes(method.desc).map { it.size }
            while (next < slot) {
                next += sizes[index++]
            }

            return index
        }

        /**
         * @return the number of local variable slots that `this` and the parameters use
         */
        private fun parameterSlots(method: MethodNode): Int = instanceSlots(method) + Type.getArgumentTypes(method.desc).sumOf { it.size }

        /**
         * @return the number of local variable slots that `this` uses
         */
        private fun instanceSlots(method: MethodNode): Int = if (method.access and Opcodes.ACC_STATIC == 0) 1 else 0

        /**
         * The origins of a check site in one of the methods that it is followed through.
         *
         * @property method the method
         * @property node the origin of the node
         * @property fallback the origin of the default, or `null` if the site has none
         */
        private data class Captured(val method: MethodNode, val node: Origin, val fallback: Origin?)

        /**
         * A place that makes a lambda.
         *
         * @property method the method
         * @property instruction the instruction that captures the values
         */
        private data class Creator(val method: MethodNode, val instruction: InvokeDynamicInsnNode)

        private companion object {
            const val LAMBDA = "lambda$"
        }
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
