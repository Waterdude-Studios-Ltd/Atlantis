package de.waterdu.atlantis.addon.gradle.permissions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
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
