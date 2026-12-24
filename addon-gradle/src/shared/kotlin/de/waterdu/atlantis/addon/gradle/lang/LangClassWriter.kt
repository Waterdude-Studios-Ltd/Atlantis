package de.waterdu.atlantis.addon.gradle.lang

/**
 * Writes the Java class of a lang file: one `LangEntry` constant for each text, and one nested class for each group,
 * in file order. The source holds only ASCII characters, and the same lang file always gives the same source.
 */
object LangClassWriter {

    /**
     * The path of the lang file in the jar.
     */
    const val LANG_FILE = "META-INF/atlantis/lang.toml"

    private const val STRING = "java.lang.String"
    private const val LANG_ENTRY = "de.waterdu.atlantis.lang.LangEntry"
    private const val LANG_PREFIXES = "de.waterdu.atlantis.lang.LangPrefixes"
    private const val MESSAGE = "de.waterdu.atlantis.lang.Message"
    private const val EXCEPTION_UTILS = "de.waterdu.atlantis.util.java.ExceptionUtils"
    private const val INDENT = "    "

    private val IDENTIFIER = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private val PACKAGE = Regex("${IDENTIFIER.pattern}(\\.${IDENTIFIER.pattern})*")
    private val PLACEHOLDER = Regex("%([a-z][a-z0-9_]*)%")

    /**
     * Writes the Java source of the class of a lang file.
     *
     * @param source the lang file
     * @param modId the ID of the mod or addon that owns the texts
     * @param packageName the package of the class
     * @param className the simple name of the class
     * @return the source, with `\n` line endings
     * @throws IllegalArgumentException if the package or the class name is not a valid Java name
     * @throws LangSourceException if a group or a text has the name of the class
     */
    fun write(source: LangSource, modId: String, packageName: String, className: String): String {
        require(PACKAGE.matches(packageName)) { "The package of the lang class, '$packageName', is not a valid Java package name" }
        require(IDENTIFIER.matches(className)) { "The name of the lang class, '$className', is not a valid Java class name" }
        val clashes = classNameClashes(source.root, className)
        if (clashes.isNotEmpty()) {
            throw LangSourceException(clashes)
        }

        val out = StringBuilder()
        out.append("package ").append(packageName).append(";\n\n")
        javadoc(out, "", listOf("The texts of ${javadocText(modId)}, from $LANG_FILE. Generated: change the lang file, not this class."))
        out.append("public final class ").append(className).append(" {\n\n")
        javadoc(out, INDENT, listOf("The ID of the mod that owns the texts."))
        out.append(INDENT).append("public static final ").append(STRING).append(" MOD = ").append(literal(modId)).append(";\n\n")
        javadoc(out, INDENT, listOf("The prefixes of the texts, from the <code>prefixes</code> table."))
        out.append(INDENT).append("private static final ").append(LANG_PREFIXES).append(" PREFIXES = new ").append(LANG_PREFIXES).append("(\n")
        val prefixes = source.prefixes
        out.append(INDENT).append(INDENT).append(message(prefixes.prefix)).append(",\n")
        out.append(INDENT).append(INDENT).append(message(prefixes.success)).append(",\n")
        out.append(INDENT).append(INDENT).append(message(prefixes.warning)).append("\n")
        out.append(INDENT).append(");\n\n")
        members(out, source.root, className, INDENT)
        out.append("}\n")

        return out.toString()
    }

    /**
     * Finds the groups and texts with the name of the class, at any depth. Java does not allow a nested class with the
     * name of a class that holds it, and the lang file checks refuse a text with the name of a group that holds it.
     *
     * @param nodes the nodes of a group, or the top-level nodes of the lang file
     * @param className the simple name of the class
     * @return an error for each node with the name of the class, in file order
     */
    private fun classNameClashes(nodes: List<LangNode>, className: String): List<String> = nodes.flatMap { node ->
        val clash = if (LangSources.pascal(node.key) == className) {
            listOf("$LANG_FILE: ${node.path}: its name $className is the same as the name of the generated class. Change the key or the class name.")
        } else {
            emptyList()
        }

        clash + if (node is LangGroup) classNameClashes(node.children, className) else emptyList()
    }

    /**
     * Writes the constants and nested classes of a group, and the private constructor of its class.
     *
     * @param out the source to append to
     * @param nodes the nodes of the group, in file order
     * @param className the simple name of the class of the group
     * @param indent the indent of the members
     */
    private fun members(out: StringBuilder, nodes: List<LangNode>, className: String, indent: String) {
        for (node in nodes) {
            val name = LangSources.pascal(node.key)
            when (node) {
                is LangItem -> {
                    javadoc(out, indent, entryJavadoc(node.text))
                    out.append(indent).append("public static final ").append(LANG_ENTRY).append(' ').append(name).append(" = ").append(LANG_ENTRY)
                        .append(".of(MOD, ").append(literal(node.path)).append(", ").append(message(node.text)).append(", PREFIXES);\n\n")
                }
                is LangGroup -> {
                    javadoc(out, indent, listOf("The texts of the <code>${javadocText(node.path)}</code> group."))
                    out.append(indent).append("public static final class ").append(name).append(" {\n\n")
                    members(out, node.children, name, indent + INDENT)
                    out.append(indent).append("}\n\n")
                }
            }
        }

        out.append(indent).append("private ").append(className).append("() {\n")
        out.append(indent).append(INDENT).append(EXCEPTION_UTILS).append(".throwCannotInstantiateClassException();\n")
        out.append(indent).append("}\n")
    }

    /**
     * Makes the Javadoc lines of a text: its default, and its placeholders if it has any. A default without a visible
     * character is written as words, as Javadoc warns about an empty `code` tag.
     *
     * @param text the text
     * @return the lines, without the comment marks
     */
    private fun entryJavadoc(text: LangText): List<String> {
        val default = when {
            text.message.isEmpty() -> "Default: an empty text."
            text.message.isBlank() -> "Default: a text of only white space."
            else -> "Default: <code>${javadocText(text.message)}</code>"
        }
        val lines = mutableListOf(default)
        val placeholders = listOfNotNull(text.message, text.article, text.plural)
            .flatMap { part -> PLACEHOLDER.findAll(part).map { it.groupValues[1] } }
            .distinct()
        if (placeholders.isNotEmpty()) {
            lines += "<p>"
            lines += "Placeholders: " + placeholders.joinToString(", ") { "<code>$it</code>" }
        }

        return lines
    }

    /**
     * Writes a Javadoc comment.
     *
     * @param out the source to append to
     * @param indent the indent of the comment
     * @param lines the lines of the comment, without the comment marks
     */
    private fun javadoc(out: StringBuilder, indent: String, lines: List<String>) {
        out.append(indent).append("/**\n")
        lines.forEach { out.append(indent).append(" * ").append(it).append('\n') }
        out.append(indent).append(" */\n")
    }

    /**
     * Makes the expression that creates the `Message` of a text, with its article and plural if the text has them.
     *
     * @param text the text
     * @return the expression
     */
    private fun message(text: LangText): String {
        val expression = StringBuilder(MESSAGE).append(".of(").append(literal(text.message)).append(')')
        text.article?.let { expression.append(".withArticle(").append(literal(it)).append(')') }
        text.plural?.let { expression.append(".withPlural(").append(literal(it)).append(')') }

        return expression.toString()
    }

    /**
     * Makes a Java string literal. Backslashes, quotes, control characters and every character outside ASCII are
     * escaped.
     *
     * @param value the string
     * @return the literal, with its quotes
     */
    private fun literal(value: String): String {
        val out = StringBuilder("\"")
        for (c in value) {
            when {
                c == '\\' -> out.append("\\\\")
                c == '"' -> out.append("\\\"")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c.code < 0x20 || c.code >= 0x7F -> out.append(unicodeEscape(c.code))
                else -> out.append(c)
            }
        }

        return out.append('"').toString()
    }

    /**
     * Makes text safe to show in a Javadoc comment. `&`, `<`, `>`, `@`, `{`, `}` and backslashes become HTML entities,
     * as does the `/` of `*&#47;`. A control character, also one from U+0080 to U+009F, and a surrogate without its pair
     * are shown as their Java escape, because Javadoc refuses their entities. Every other character outside ASCII
     * becomes the entity of its code point.
     *
     * @param value the text
     * @return the safe text
     */
    private fun javadocText(value: String): String {
        val out = StringBuilder()
        value.codePoints().forEach { code ->
            when {
                code == '&'.code -> out.append("&amp;")
                code == '<'.code -> out.append("&lt;")
                code == '>'.code -> out.append("&gt;")
                code == '@'.code -> out.append("&#64;")
                code == '{'.code -> out.append("&#123;")
                code == '}'.code -> out.append("&#125;")
                code == '\\'.code -> out.append("&#92;")
                code < 0x20 || code in 0x7F..0x9F || code in 0xD800..0xDFFF -> out.append(literal(Character.toString(code)).removeSurrounding("\"").replace("\\", "&#92;"))
                code > 0x7F -> out.append("&#").append(code).append(';')
                else -> out.appendCodePoint(code)
            }
        }

        return out.toString().replace("*/", "*&#47;")
    }

    /**
     * Makes the Java Unicode escape of a UTF-16 character.
     *
     * @param code the character
     * @return the escape, such as `\u00e9`
     */
    private fun unicodeEscape(code: Int): String = "\\u" + Integer.toHexString(code).padStart(4, '0')
}
