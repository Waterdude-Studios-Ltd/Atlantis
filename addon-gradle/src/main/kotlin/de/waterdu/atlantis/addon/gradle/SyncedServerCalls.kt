package de.waterdu.atlantis.addon.gradle

import de.waterdu.atlantis.network.internal.SyncedScan
import org.objectweb.asm.Handle
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.analysis.AnalyzerException
import org.objectweb.asm.tree.analysis.Frame
import org.objectweb.asm.tree.analysis.SourceValue

/**
 * Finds the code of a client class that calls `get` or `set` of `Synced.PerPlayer` or `Synced.Global`. Both always use
 * the server, so client code that calls them works in single player. On a client of a server, `get` fails, and `set`
 * changes nothing that the server or a client reads. Client code reads a synced value with `local()`.
 */
internal object SyncedServerCalls {

    private const val GET = "get"
    private const val SET = "set"
    private val OWNERS = setOf("de/waterdu/atlantis/network/Synced\$PerPlayer", "de/waterdu/atlantis/network/Synced\$Global")

    /**
     * Finds the calls and method references of `get` and `set` in a class, also in its lambdas.
     *
     * @param bytes the class file
     * @return a message for each one, which names the class, the synced value if it is known, and the line
     */
    fun find(bytes: ByteArray): List<String> {
        val node = SyncedScan.read(bytes)
        return node.methods.flatMap { method ->
            val calls = method.instructions.mapNotNull { instruction -> calledMethod(instruction)?.let { instruction to it } }
            if (calls.isEmpty()) {
                return@flatMap emptyList()
            }

            val frames = frames(node, method)
            calls.map { (call, name) ->
                val value = frames?.let { value(call, it, method) }?.let { "the synced value $it" } ?: "a synced value"
                val place = SyncedScan.location(node, call)
                val className = node.name.replace('/', '.')
                if (name == GET) {
                    "The client class $className reads $value with get$place. get reads the server, so it fails on a client of a server. Use local()."
                } else {
                    "The client class $className sets $value with set$place. Only the server sets a value. Put this code in main."
                }
            }
        }.distinct()
    }

    /**
     * Gives the method of a synced value for the server that an instruction calls or references.
     *
     * @param instruction an instruction
     * @return `get` or `set`, or `null` if the instruction uses neither
     */
    private fun calledMethod(instruction: AbstractInsnNode): String? = when (instruction) {
        is MethodInsnNode -> instruction.name.takeIf { isServerMethod(instruction.owner, it) }
        is InvokeDynamicInsnNode -> instruction.bsmArgs.filterIsInstance<Handle>().firstOrNull { isServerMethod(it.owner, it.name) }?.name
        else -> null
    }

    /**
     * Tells if a method is `get` or `set` of a synced value.
     *
     * @param owner the internal name of the class of the method
     * @param name the name of the method
     * @return `true` if it is
     */
    private fun isServerMethod(owner: String, name: String): Boolean = (name == GET || name == SET) && owner in OWNERS

    /**
     * Finds the source of each value on the stack of a method.
     *
     * @param node the class of the method
     * @param method the method
     * @return the frame before each instruction, or `null` if the code cannot be read
     */
    private fun frames(node: ClassNode, method: MethodNode): Array<Frame<SourceValue>?>? = try {
        SyncedScan.frames(node.name, method)
    } catch (_: AnalyzerException) {
        null
    }

    /**
     * Gives the field or the getter that a call takes its synced value from.
     *
     * @param call the call or method reference
     * @param frames the frame before each instruction of the method
     * @param method the method
     * @return the class and the name of the field or getter, or `null` if the value comes from something else
     */
    private fun value(call: AbstractInsnNode, frames: Array<Frame<SourceValue>?>, method: MethodNode): String? {
        val frame = frames[method.instructions.indexOf(call)]
        val depth = when (call) {
            is MethodInsnNode -> Type.getArgumentTypes(call.desc).size + 1
            is InvokeDynamicInsnNode -> Type.getArgumentTypes(call.desc).size
            else -> 0
        }
        val source = if (frame == null || depth == 0) null else SyncedScan.origin(frame.getStack(frame.stackSize - depth))
        return when {
            source is FieldInsnNode && isSynced(Type.getType(source.desc)) -> "${simpleName(source.owner)}.${source.name}"
            source is MethodInsnNode && isSynced(Type.getReturnType(source.desc)) -> "${simpleName(source.owner)}.${source.name}()"
            else -> null
        }
    }

    /**
     * Tells if a type is a synced value. A cast value, such as an element of a list, comes from another type.
     *
     * @param type the type of a field or the return type of a method
     * @return `true` if it is
     */
    private fun isSynced(type: Type): Boolean = type.sort == Type.OBJECT && type.internalName in OWNERS

    /**
     * Gives the name of a class without its package.
     *
     * @param internalName the internal name of the class
     * @return the name, with a dot between a class and its nested class
     */
    private fun simpleName(internalName: String): String = internalName.substringAfterLast('/').replace('$', '.')
}
