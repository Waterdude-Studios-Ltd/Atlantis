package de.waterdu.atlantis.addon.gradle.lang

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.extension
import kotlin.io.path.writeText

/**
 * Tests the Java source that [LangClassWriter] writes from a lang file.
 */
class LangClassWriterTest {

    @TempDir
    lateinit var directory: Path

    /**
     * Checks that the example of the spec gives the package, `MOD`, `PREFIXES`, its entries and its groups, with the
     * path and plural of each entry.
     */
    @Test
    fun writesTheSpecExample() {
        val java = write(SPEC_EXAMPLE)
        val lines = java.lines()

        assertEquals("package de.waterdu.aquagyms;", lines[0])
        assertTrue(java.contains(" * The texts of aquagyms, from META-INF/atlantis/lang.toml. Generated: change the lang file, not this class.\n"), java)
        assertTrue(java.contains("public final class Strings {\n"), java)
        assertTrue(java.contains("    public static final java.lang.String MOD = \"aquagyms\";\n"), java)
        assertTrue(java.contains("    private static final de.waterdu.atlantis.lang.LangPrefixes PREFIXES = new de.waterdu.atlantis.lang.LangPrefixes(\n"), java)
        assertTrue(java.contains("        de.waterdu.atlantis.file.Message.of(\"<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> \"),\n"), java)
        assertTrue(java.contains("    public static final de.waterdu.atlantis.lang.LangEntry NotAPlayer = de.waterdu.atlantis.lang.LangEntry.of(MOD, \"not_a_player\", de.waterdu.atlantis.file.Message.of(\"Only players can use this command!\"), PREFIXES);\n"), java)
        assertTrue(java.contains("     * The texts of the <code>gym</code> group.\n"), java)
        assertTrue(java.contains("    public static final class Gym {\n"), java)
        assertTrue(java.contains("         * Default: <code>%facility% Gym does not exist!</code>\n         * <p>\n         * Placeholders: <code>facility</code>\n"), java)
        assertTrue(java.contains("        public static final de.waterdu.atlantis.lang.LangEntry DoesntExist = de.waterdu.atlantis.lang.LangEntry.of(MOD, \"gym.doesnt_exist\", de.waterdu.atlantis.file.Message.of(\"%facility% Gym does not exist!\"), PREFIXES);\n"), java)
        assertTrue(java.contains("         * Placeholders: <code>facility_full_name</code>, <code>difficulty</code>\n"), java)
        assertTrue(java.contains("        public static final de.waterdu.atlantis.lang.LangEntry Day = de.waterdu.atlantis.lang.LangEntry.of(MOD, \"time.day\", de.waterdu.atlantis.file.Message.of(\"%count% day\").withPlural(\"s\"), PREFIXES);\n"), java)
        assertTrue(java.contains("        private Gym() {\n            de.waterdu.atlantis.util.java.ExceptionUtils.throwCannotInstantiateClassException();\n        }\n"), java)
        assertTrue(java.endsWith("    private Strings() {\n        de.waterdu.atlantis.util.java.ExceptionUtils.throwCannotInstantiateClassException();\n    }\n}\n"), java)
        assertTrue(java.indexOf("MOD =") < java.indexOf("PREFIXES =") && java.indexOf("PREFIXES =") < java.indexOf("NotAPlayer ="), java)
        assertTrue(java.indexOf("class Gym") < java.indexOf("class Venue") && java.indexOf("class Venue") < java.indexOf("class Time"), java)
    }

    /**
     * Checks that a group or an entry with the name of the generated class fails at any depth, as Java does not allow
     * a nested class with the name of a class that holds it.
     */
    @Test
    fun outerClassNameClashFails() {
        val errors = assertThrows(LangSourceException::class.java) { write(SPEC_EXAMPLE, className = "Gym") }.errors

        assertEquals(listOf("$FILE: gym: its name Gym is the same as the name of the generated class. Change the key or the class name."), errors)

        val nested = assertThrows(LangSourceException::class.java) {
            write(withPrefixes("[menu]\nstrings = \"x\"\n\n[menu.page.strings]\ntitle = \"y\""))
        }.errors
        assertEquals(2, nested.size, nested.toString())
        assertTrue(nested[0].startsWith("$FILE: menu.strings: "), nested[0])
        assertTrue(nested[1].startsWith("$FILE: menu.page.strings: "), nested[1])
    }

    /**
     * Checks that quotes, backslashes and characters outside ASCII are escaped in the string literal, and that `*` `/`,
     * `@`, `{`, `}`, `<`, `>`, `&` and backslashes are escaped in the Javadoc.
     */
    @Test
    fun escapesJavaAndJavadoc() {
        val java = write(withPrefixes("quote = \"He said \\\"*/ {@code} é\\\" <b> & C:\\\\users\""))

        assertTrue(java.contains("Message.of(\"He said \\\"*/ {@code} \\u00e9\\\" <b> & C:\\\\users\")"), java)
        assertTrue(java.contains(" * Default: <code>He said \"*&#47; &#123;&#64;code&#125; &#233;\" &lt;b&gt; &amp; C:&#92;users</code>\n"), java)
        assertTrue(java.all { it.code < 0x80 }, java)
    }

    /**
     * Checks that characters whose entities Javadoc refuses, and a text of only spaces, are written in another way.
     */
    @Test
    fun javadocGetsNoRefusedEntities() {
        val java = write(withPrefixes("wrong = \"a\u0082b\"\nspaces = \"  \""))

        assertTrue(java.contains("Default: <code>a&#92;u0082b</code>"), java)
        assertTrue(java.contains("Default: a text of only white space."), java)
        assertFalse(java.contains("&#130;"), java)
    }

    /**
     * Checks that the generated source compiles as ASCII, with every lint and Javadoc check, and that the
     * Javadoc tool takes it, against stubs of the
     * Atlantis classes that it uses. A group named like a `java.lang` class shows that the qualified names hold.
     */
    @Test
    fun generatedSourceCompiles() {
        val toml = withPrefixes(
            """
            top = "Top %player%"
            path = 'C:\users\unknown'
            empty = ""
            spaces = "  "
            wrong = "a\u0082b"
            lines = ""${'"'}
            one
            two${"\t"}tab""${'"'}

            [string]
            text = { message = "%count% item", article = "an ", plural = "s" }
            emoji = "♆ 😀 */ @param {@link x}"

            [menu.buttons.close]
            label = "Close"
            """.trimIndent()
        )
        val sources = directory.resolve("src")
        STUBS.forEach { (path, text) ->
            val file = sources.resolve(path)
            Files.createDirectories(file.parent)
            file.writeText(text)
        }

        val generated = sources.resolve("de/waterdu/test/Strings.java")
        Files.createDirectories(generated.parent)
        Files.write(generated, write(toml, packageName = "de.waterdu.test").toByteArray(Charsets.UTF_8))

        val classes = directory.resolve("classes")
        Files.createDirectories(classes)
        val files = Files.walk(sources).use { stream -> stream.filter { it.extension == "java" }.map { it.toString() }.toList() }
        val output = ByteArrayOutputStream()
        val arguments = arrayOf("-encoding", "US-ASCII", "-Xlint:all", "-Xdoclint:all,-missing", "-Werror", "-classpath", classes.toString(), "-d", classes.toString())
        val status = ToolProvider.getSystemJavaCompiler().run(null, output, output, *arguments, *files.toTypedArray())

        assertEquals(0, status, output.toString())
        assertTrue(Files.isRegularFile(classes.resolve("de/waterdu/test/Strings\$String.class")))

        val javadoc = ByteArrayOutputStream()
        val javadocStatus = ToolProvider.getSystemDocumentationTool().run(null, javadoc, javadoc, "-encoding", "US-ASCII", "-Xdoclint:all,-missing", "-quiet", "-d", directory.resolve("javadoc").toString(), *files.toTypedArray())
        assertEquals(0, javadocStatus, javadoc.toString())
        assertTrue(Files.isRegularFile(classes.resolve("de/waterdu/test/Strings\$Menu\$Buttons\$Close.class")))
    }

    /**
     * Checks that one lang file always gives the same source.
     */
    @Test
    fun outputIsStable() {
        assertEquals(write(SPEC_EXAMPLE), write(SPEC_EXAMPLE))
    }

    private fun write(toml: String, packageName: String = "de.waterdu.aquagyms", className: String = "Strings"): String =
        LangClassWriter.write(LangSources.parse(toml, FILE), "aquagyms", packageName, className)

    private fun withPrefixes(toml: String): String = toml + "\n\n" + PREFIXES

    companion object {

        private const val FILE = "META-INF/atlantis/lang.toml"

        private val PREFIXES = """
            [prefixes]
            prefix = "<gray>"
            success = "<green>"
            warning = "<red>"
        """.trimIndent()

        private val SPEC_EXAMPLE = """
            not_a_player = "Only players can use this command!"

            [prefixes]
            prefix = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> "
            success = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> "
            warning = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> "

            [gym]
            doesnt_exist = "%facility% Gym does not exist!"

            [venue]
            no_data = "%facility_full_name% has no data for the difficulty %difficulty%."

            [time]
            day = { message = "%count% day", plural = "s" }
        """.trimIndent()

        private val STUBS = mapOf(
            "de/waterdu/atlantis/file/Message.java" to """
                package de.waterdu.atlantis.file;

                public final class Message {
                    public static <T> Message of(T message) { return new Message(); }
                    public Message withArticle(String article) { return this; }
                    public Message withPlural(String plural) { return this; }
                }
            """.trimIndent(),
            "de/waterdu/atlantis/lang/LangPrefixes.java" to """
                package de.waterdu.atlantis.lang;

                public record LangPrefixes(de.waterdu.atlantis.file.Message prefix, de.waterdu.atlantis.file.Message success, de.waterdu.atlantis.file.Message warning) {
                }
            """.trimIndent(),
            "de/waterdu/atlantis/lang/LangEntry.java" to """
                package de.waterdu.atlantis.lang;

                public final class LangEntry {
                    public static LangEntry of(String mod, String path, de.waterdu.atlantis.file.Message defaultMessage, LangPrefixes defaultPrefixes) { return new LangEntry(); }
                }
            """.trimIndent(),
            "de/waterdu/atlantis/util/java/ExceptionUtils.java" to """
                package de.waterdu.atlantis.util.java;

                public final class ExceptionUtils {
                    public static void throwCannotInstantiateClassException() {
                    }
                }
            """.trimIndent(),
        )
    }
}
