package de.waterdu.atlantis.addon.gradle.permissions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import javax.tools.ToolProvider
import kotlin.io.path.extension
import kotlin.io.path.readBytes
import kotlin.io.path.writeText

/**
 * Tests [PermissionScanner] on classes that it compiles from Java sources, against stubs of the Atlantis permission
 * classes.
 */
class PermissionScannerTest {

    @TempDir
    lateinit var directory: Path

    /**
     * Checks that a constant node is recorded with the default of its site, also from a lambda body and from a
     * constant expression, and that a site without a default leaves the default to another site.
     */
    @Test
    fun recordsConstantNodes() {
        val result = scan(
            """
            public class Sites {
                static final String BASE = "mod.command";

                boolean direct(Object source) {
                    return Permissions.check(source, "mod.use", PermissionDefault.ALL);
                }

                java.util.function.Predicate<Object> lambda() {
                    return source -> Permissions.check(source, BASE + ".reload", PermissionDefault.GAMEMASTER);
                }

                boolean withoutDefault(Object source) {
                    return Permissions.hasPermission(source, "mod.use");
                }
            }
            """
        )

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(mapOf("mod.command.reload" to "GAMEMASTER", "mod.use" to "ALL"), result.nodes.associate { it.node to it.fallback })
        assertEquals(2, result.nodes.single { it.node == "mod.use" }.sites.size)
    }

    /**
     * Checks that a node from a parameter is skipped as a forwarding wrapper, and that a node built at runtime is a
     * dynamic site.
     */
    @Test
    fun separatesForwardingAndDynamicSites() {
        val result = scan(
            """
            public class Sites {
                boolean forward(Object source, String node) {
                    return Permissions.check(source, node, PermissionDefault.ALL);
                }

                boolean dynamic(Object source, String suffix) {
                    return Permissions.check(source, "mod.admin." + suffix, PermissionDefault.GAMEMASTER);
                }
            }
            """
        )

        assertTrue(result.nodes.isEmpty())
        assertEquals(1, result.dynamic.size)
        assertTrue(result.dynamic.single().startsWith("Sites#dynamic"))
    }

    /**
     * Checks that a node that a lambda captures is followed to the method that makes the lambda: a node built at runtime
     * is a dynamic site, a literal in a local variable is recorded with its captured default, and a parameter of the
     * method is a forwarding wrapper. The same holds for a lambda in a lambda. A node that is a parameter of the lambda
     * itself is a dynamic site, because no caller of it is a check site.
     */
    @Test
    fun followsCapturedNodes() {
        val result = scan(
            """
            public class Sites {
                java.util.function.Predicate<Object> built(String name) {
                    var node = "mod." + name;
                    return source -> Permissions.check(source, node, PermissionDefault.ALL);
                }

                java.util.function.Predicate<Object> literal() {
                    var node = "mod.literal";
                    var fallback = PermissionDefault.ADMIN;
                    return source -> Permissions.check(source, node, fallback);
                }

                java.util.function.Predicate<Object> forward(String node, PermissionDefault fallback) {
                    return source -> this.toString() != null && Permissions.check(source, node, fallback);
                }

                java.util.function.Supplier<java.util.function.Predicate<Object>> nested(String name) {
                    var first = "mod.nested";
                    var second = name + ".nested";
                    return () -> source -> Permissions.check(source, first, PermissionDefault.OWNER) || Permissions.check(source, second, PermissionDefault.OWNER);
                }

                void each(java.util.List<String> nodes, Object source) {
                    nodes.forEach(node -> Permissions.check(source, node, PermissionDefault.ALL));
                }
            }
            """
        )

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(mapOf("mod.literal" to "ADMIN", "mod.nested" to "OWNER"), result.nodes.associate { it.node to it.fallback })
        assertEquals(3, result.dynamic.size, "${result.dynamic}")
        assertEquals(listOf("built", "each", "nested"), result.dynamic.map { it.substringAfter("lambda$").substringBefore('$') }.sorted())
    }

    /**
     * Checks that captured nodes are followed out of the lambdas that the Kotlin compiler makes too, and that a local
     * function that makes a reference to itself does not stop the scan.
     */
    @Test
    fun followsCapturedNodesInKotlin() {
        val scanner = PermissionScanner()
        for (name in listOf("KotlinSites", "KotlinSitesKt")) {
            scanner.scan(KotlinSites::class.java.getResourceAsStream("$name.class")!!.use { it.readBytes() })
        }
        val result = scanner.result()

        assertEquals(emptyList<String>(), result.errors)
        assertTrue(result.nodes.isEmpty())
        assertEquals(listOf("built", "repeated"), result.dynamic.map { it.substringAfter('#').substringBefore('$') }, "${result.dynamic}")
    }

    /**
     * Checks a method that makes a reference to itself, which Kotlin 2.2 makes of a local function in a lambda that passes
     * itself on, such as `repeated` in `KotlinSites.kt`. Later compilers put a method between the two, so the shape is
     * generated here.
     */
    @Test
    fun followsAFunctionThatPassesItselfOn() {
        val name = "repeated\$lambda\$0\$schedule"

        val result = scanInTime(generated(mapOf(name to listOf(name))))

        assertEquals(emptyList<String>(), result.errors)
        assertTrue(result.nodes.isEmpty())
        assertEquals(listOf("Generated#$name: the node is not a constant"), result.dynamic)
    }

    /**
     * Checks lambdas that make each other. Each of 40 lambdas makes all of them, so the number of paths between them is
     * far too large to follow each one. The literal that one method outside gives them is found, and so is a dynamic site
     * if no method outside makes one.
     */
    @Test
    fun followsLambdasThatMakeEachOther() {
        val names = List(40) { "lambda\$loop\$$it" }

        val closed = scanInTime(generated(names.associateWith { names }))
        assertTrue(closed.nodes.isEmpty())
        assertEquals(40, closed.dynamic.size)

        val open = scanInTime(generated(names.associateWith { names } + ("outside" to listOf(names.first()))))
        assertEquals(listOf("mod.generated"), open.nodes.map { it.node })
        assertEquals(40, open.nodes.single().sites.size)
        assertTrue(open.dynamic.isEmpty(), "${open.dynamic}")
    }

    /**
     * Checks a node that a chain of 5000 lambdas passes on, and a class with that many lambdas.
     */
    @Test
    fun followsALongChainOfLambdas() {
        val names = List(5_000) { "lambda\$chain\$$it" }
        val calls = names.zipWithNext { inner, outer -> outer to listOf(inner) }.toMap() + (names.first() to emptyList()) + ("outside" to listOf(names.last()))

        val result = scanInTime(generated(calls, sites = setOf(names.first())))

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(listOf("mod.generated"), result.nodes.map { it.node })
    }

    /**
     * Checks a literal that is copied through 2000 local variables.
     */
    @Test
    fun followsALongChainOfLocalVariables() {
        val count = 2_000
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "Generated", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_STATIC, "copies", "()V", null, null).apply {
            visitCode()
            visitLdcInsn("mod.generated")
            visitVarInsn(Opcodes.ASTORE, 0)
            repeat(count) {
                visitVarInsn(Opcodes.ALOAD, it)
                visitVarInsn(Opcodes.ASTORE, it + 1)
            }
            visitCheck { visitVarInsn(Opcodes.ALOAD, count) }
            visitInsn(Opcodes.RETURN)
            visitMaxs(0, 0)
            visitEnd()
        }

        val result = scanInTime(writer.toByteArray())

        assertEquals(listOf("mod.generated"), result.nodes.map { it.node })
    }

    /**
     * Checks that a file that is not a class and a class whose code cannot be analyzed give an error that names them, and
     * that the scan of the other classes goes on.
     */
    @Test
    fun anErrorNamesItsClass() {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "example/Broken", null, "java/lang/Object", null)
        writer.visitMethod(Opcodes.ACC_STATIC, "broken", "()V", null, null).apply {
            visitCode()
            visitCheck { visitInsn(Opcodes.POP) }
            visitInsn(Opcodes.RETURN)
            visitMaxs(4, 0)
            visitEnd()
        }

        val scanner = PermissionScanner()
        scanner.scan(byteArrayOf(1, 2, 3), "example/NoClass.class")
        scanner.scan(writer.toByteArray(), "example/Broken.class")
        scanner.scan(generated(mapOf("lambda\$one" to emptyList(), "outside" to listOf("lambda\$one"))))
        val result = scanner.result()

        assertEquals(2, result.errors.size, "${result.errors}")
        assertTrue("example/NoClass.class" in result.errors[0], result.errors[0])
        assertTrue("example.Broken" in result.errors[1], result.errors[1])
        assertEquals(listOf("mod.generated"), result.nodes.map { it.node })
    }

    /**
     * Scans a class, and fails if that takes more than 30 seconds.
     *
     * @param bytes the bytes of the class file
     * @return the result of the scan
     */
    private fun scanInTime(bytes: ByteArray): PermissionScanner.Result = assertTimeoutPreemptively(Duration.ofSeconds(30), ThrowingSupplier {
        PermissionScanner().apply { scan(bytes) }.result()
    })

    /**
     * Makes a class with static methods that make lambdas of each other. Each method whose name has `lambda` gets a node
     * as its only parameter and passes it on. Each other method passes on `mod.generated`.
     *
     * @param methods the names of the methods, with the names of the methods that each one makes a lambda of
     * @param sites the methods that check their node
     * @return the bytes of the class file
     */
    private fun generated(methods: Map<String, List<String>>, sites: Set<String> = methods.keys.filter { "lambda" in it }.toSet()): ByteArray {
        val factory = Handle(
            Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
            "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;", false
        )
        val run = Type.getMethodType("()V")
        val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "Generated", null, "java/lang/Object", null)
        for ((name, made) in methods) {
            val lambda = "lambda" in name
            writer.visitMethod(Opcodes.ACC_STATIC, name, if (lambda) "(Ljava/lang/String;)V" else "()V", null, null).apply {
                val node = { if (lambda) visitVarInsn(Opcodes.ALOAD, 0) else visitLdcInsn("mod.generated") }
                visitCode()
                if (name in sites) {
                    visitCheck(node)
                }

                for (other in made) {
                    node()
                    visitInvokeDynamicInsn("run", "(Ljava/lang/String;)Ljava/lang/Runnable;", factory, run, Handle(Opcodes.H_INVOKESTATIC, "Generated", other, "(Ljava/lang/String;)V", false), run)
                    visitInsn(Opcodes.POP)
                }
                visitInsn(Opcodes.RETURN)
                visitMaxs(0, 0)
                visitEnd()
            }
        }

        return writer.toByteArray()
    }

    /**
     * Adds a check of a node.
     *
     * @param node adds the node
     */
    private fun MethodVisitor.visitCheck(node: () -> Unit) {
        visitInsn(Opcodes.ACONST_NULL)
        node()
        visitFieldInsn(Opcodes.GETSTATIC, "de/waterdu/atlantis/permission/PermissionDefault", "ALL", "Lde/waterdu/atlantis/permission/PermissionDefault;")
        visitMethodInsn(Opcodes.INVOKESTATIC, "de/waterdu/atlantis/permission/Permissions", "check", "(Ljava/lang/Object;Ljava/lang/String;Lde/waterdu/atlantis/permission/PermissionDefault;)Z", false)
        visitInsn(Opcodes.POP)
    }

    /**
     * Checks that a default from a field of the mod, and not from a `PermissionDefault` constant, is not recorded,
     * and does not conflict with a site that gives the constant.
     */
    @Test
    fun ignoresDefaultsThatAreNotConstants() {
        val result = scan(
            """
            public class Sites {
                static final PermissionDefault ADMIN = PermissionDefault.GAMEMASTER;

                void sites(Object source) {
                    Permissions.check(source, "mod.own", ADMIN);
                    Permissions.check(source, "mod.mixed", ADMIN);
                    Permissions.check(source, "mod.mixed", PermissionDefault.GAMEMASTER);
                }
            }
            """
        )

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(mapOf("mod.mixed" to "GAMEMASTER", "mod.own" to null), result.nodes.associate { it.node to it.fallback })
    }

    /**
     * Checks that the node of the ready-made reload sub-command of an addon command is recorded with its default, as
     * the nodes of `requires` are.
     */
    @Test
    fun recordsTheNodeOfTheReloadCommand() {
        val result = scan(
            """
            public class Sites {
                Object reloadCommand(String node, PermissionDefault fallback) {
                    return null;
                }

                Object requires(String node, PermissionDefault fallback) {
                    return null;
                }

                void build() {
                    this.reloadCommand("mod.admin.reload", PermissionDefault.GAMEMASTER);
                    this.requires("mod.admin.editor", PermissionDefault.ADMIN);
                }
            }
            """
        )

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(mapOf("mod.admin.reload" to "GAMEMASTER", "mod.admin.editor" to "ADMIN"), result.nodes.associate { it.node to it.fallback })
    }

    /**
     * Checks that a constructor and a method with another name are not check sites, even with a `String` and a
     * `PermissionDefault` parameter.
     */
    @Test
    fun ignoresOtherMethods() {
        val result = scan(
            """
            public class Sites {
                record Entry(String node, PermissionDefault fallback) {}

                static void register(String node, PermissionDefault fallback) {}

                void build() {
                    new Entry("mod.entry", PermissionDefault.ALL);
                    register("mod.register", PermissionDefault.ALL);
                }
            }
            """
        )

        assertTrue(result.nodes.isEmpty())
        assertTrue(result.dynamic.isEmpty())
    }

    /**
     * Checks that a node that is not valid and a node with two different defaults are errors.
     */
    @Test
    fun reportsInvalidNodesAndConflicts() {
        val result = scan(
            """
            public class Sites {
                void sites(Object source) {
                    Permissions.check(source, "Mod.Use", PermissionDefault.ALL);
                    Permissions.check(source, "mod.shared", PermissionDefault.ALL);
                    Permissions.check(source, "mod.shared", PermissionDefault.OWNER);
                }
            }
            """
        )

        assertEquals(2, result.errors.size)
        assertTrue(result.errors.any { "'Mod.Use'" in it })
        assertTrue(result.errors.any { "'mod.shared'" in it && "ALL" in it && "OWNER" in it })
    }

    /**
     * Checks that a `@DynamicPermissions` method is recorded with the default of the annotation, and that a method that
     * is not static or has a wrong return type is an error.
     */
    @Test
    fun recordsProviders() {
        val result = scan(
            """
            public class Providers {
                @DynamicPermissions(PermissionDefault.ADMIN)
                static java.util.List<String> nodes() {
                    return java.util.List.of();
                }

                @DynamicPermissions
                static java.util.Map<String, PermissionDefault> mapped() {
                    return java.util.Map.of();
                }

                @DynamicPermissions
                java.util.List<String> instance() {
                    return java.util.List.of();
                }

                @DynamicPermissions
                static String wrong() {
                    return "";
                }
            }
            """
        )

        assertEquals(listOf(PermissionScanner.Provider("Providers", "mapped", "GAMEMASTER"), PermissionScanner.Provider("Providers", "nodes", "ADMIN")), result.providers)
        assertEquals(2, result.errors.size)
        assertTrue(result.errors.any { "Providers#instance" in it && "not static" in it })
        assertTrue(result.errors.any { "Providers#wrong" in it })
    }

    /**
     * Compiles the class with the stubs and scans every class file.
     *
     * @param source the source of a class in the default package that imports the permission stubs
     * @return the result of the scan
     */
    private fun scan(source: String): PermissionScanner.Result {
        val sources = directory.resolve("src")
        val classes = directory.resolve("classes")
        Files.createDirectories(sources.resolve("de/waterdu/atlantis/permission"))
        Files.createDirectories(classes)
        STUBS.forEach { (name, text) -> sources.resolve("de/waterdu/atlantis/permission/$name.java").writeText(text) }
        val className = Regex("public class (\\w+)").find(source)!!.groupValues[1]
        sources.resolve("$className.java").writeText(IMPORTS + source.trimIndent())

        val files = Files.walk(sources).use { stream -> stream.filter { it.extension == "java" }.map { it.toString() }.toList() }
        val status = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), *files.toTypedArray())
        assertEquals(0, status, "the test sources do not compile")

        val scanner = PermissionScanner()
        Files.walk(classes).use { stream ->
            stream.filter { it.extension == "class" && !it.toString().contains("de/waterdu/atlantis") }.forEach { scanner.scan(it.readBytes()) }
        }

        return scanner.result()
    }

    companion object {

        private const val IMPORTS = "import de.waterdu.atlantis.permission.*;\n\n"

        private val STUBS = mapOf(
            "PermissionDefault" to "package de.waterdu.atlantis.permission; public enum PermissionDefault { ALL, NONE, MODERATOR, GAMEMASTER, ADMIN, OWNER }",
            "Permissions" to """
                package de.waterdu.atlantis.permission;
                public final class Permissions {
                    public static boolean check(Object source, String node, PermissionDefault fallback) { return true; }
                    public static boolean hasPermission(Object source, String node) { return true; }
                }
            """.trimIndent(),
            "DynamicPermissions" to """
                package de.waterdu.atlantis.permission;
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
                @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
                public @interface DynamicPermissions { PermissionDefault value() default PermissionDefault.GAMEMASTER; }
            """.trimIndent(),
        )
    }
}
