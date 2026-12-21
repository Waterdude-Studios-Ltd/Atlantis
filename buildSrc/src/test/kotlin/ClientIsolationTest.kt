import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes

/**
 * Tests the rules of [CheckClientIsolation].
 */
class ClientIsolationTest {

    /**
     * Checks that a class outside the client package that names a client type is found, with each text that names it,
     * and that a class of the client package and a client mixin, with its nested class, are allowed.
     */
    @Test
    fun onlyClientCodeMayNameTheClientPackage() {
        val classes = linkedMapOf(
            "de/waterdu/atlantis/mod/Mods" to classNaming("de/waterdu/atlantis/mod/Mods"),
            "de/waterdu/atlantis/mod/Plain" to classNaming("de/waterdu/atlantis/mod/Plain", null),
            "de/waterdu/atlantis/client/ClientMods" to classNaming("de/waterdu/atlantis/client/ClientMods"),
            "de/waterdu/atlantis/mixin/fabric/MixinScreen" to classNaming("de/waterdu/atlantis/mixin/fabric/MixinScreen"),
            "de/waterdu/atlantis/mixin/fabric/MixinScreen\$1" to classNaming("de/waterdu/atlantis/mixin/fabric/MixinScreen\$1")
        )
        val mixins = ClientIsolation.clientMixins("""{"package": "de.waterdu.atlantis.mixin", "mixins": [], "client": ["fabric.MixinScreen"]}""")

        val offenders = ClientIsolation.offenders(classes, mixins)

        assertEquals(setOf("de/waterdu/atlantis/mixin/fabric/MixinScreen"), mixins)
        assertEquals(
            listOf(
                "de/waterdu/atlantis/mod/Mods -> ()Lde/waterdu/atlantis/client/ClientDelegate;",
                "de/waterdu/atlantis/mod/Mods -> de/waterdu/atlantis/client/ClientDelegate"
            ),
            offenders
        )
    }

    /**
     * Checks that a mixin config without a `client` list allows no class.
     */
    @Test
    fun aConfigWithoutAClientListAllowsNothing() {
        assertEquals(emptySet<String>(), ClientIsolation.clientMixins("""{"package": "de.waterdu.atlantis.mixin", "mixins": ["A"]}"""))
    }

    /**
     * Makes a class with one static method that returns a type and calls a method of it.
     *
     * @param name the internal name of the class
     * @param type the internal name of the type, or `null` for a class that names no other type
     * @return the class file
     */
    private fun classNaming(name: String, type: String? = "de/waterdu/atlantis/client/ClientDelegate"): ByteArray {
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null)
        if (type != null) {
            val method = writer.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "client", "()L$type;", null, null)
            method.visitCode()
            method.visitInsn(Opcodes.ACONST_NULL)
            method.visitTypeInsn(Opcodes.CHECKCAST, type)
            method.visitInsn(Opcodes.ARETURN)
            method.visitMaxs(0, 0)
            method.visitEnd()
        }
        writer.visitEnd()

        return writer.toByteArray()
    }
}
