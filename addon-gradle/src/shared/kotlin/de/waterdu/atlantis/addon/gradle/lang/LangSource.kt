package de.waterdu.atlantis.addon.gradle.lang

import com.electronwill.nightconfig.core.CommentedConfig
import com.electronwill.nightconfig.core.IncompatibleIntermediaryLevelException
import com.electronwill.nightconfig.core.UnmodifiableConfig
import com.electronwill.nightconfig.core.io.ParsingException
import com.electronwill.nightconfig.core.io.ParsingMode
import com.electronwill.nightconfig.toml.TomlFormat
import com.electronwill.nightconfig.toml.TomlParser
import java.io.Reader
import java.time.temporal.TemporalAccessor

/**
 * A text of a lang file, with the fields of `Message`.
 *
 * @property message the text
 * @property article the article, or `null` if the file gives none
 * @property plural the plural ending, or `null` if the file gives none
 */
data class LangText(val message: String, val article: String?, val plural: String?)

/**
 * A text or a group of a lang file.
 */
sealed interface LangNode {

    /**
     * The key of the node in the table that holds it, such as `doesnt_exist`.
     */
    val key: String

    /**
     * The keys from the top of the file to the node, joined with `.`, such as `gym.doesnt_exist`.
     */
    val path: String
}

/**
 * A group of a lang file: a table that is not a text. It holds at least one node.
 *
 * @property children the texts and groups of the group, in file order
 */
data class LangGroup(override val key: String, override val path: String, val children: List<LangNode>) : LangNode

/**
 * A text of a lang file, with its key and path.
 *
 * @property text the text
 */
data class LangItem(override val key: String, override val path: String, val text: LangText) : LangNode

/**
 * The three prefixes of a lang file, from its `prefixes` table.
 *
 * @property prefix the neutral prefix
 * @property success the prefix of a success
 * @property warning the prefix of a warning
 */
data class LangPrefixTexts(val prefix: LangText, val success: LangText, val warning: LangText)

/**
 * A lang file that passed every check of the build.
 *
 * @property prefixes the three prefixes
 * @property root the top-level texts and groups, in file order, without the prefixes
 * @property warnings the problems that do not fail the build, such as legacy codes, one per line
 */
class LangSource(val prefixes: LangPrefixTexts, val root: List<LangNode>, val warnings: List<String>)

/**
 * Signals that a lang file failed the checks of the build.
 *
 * @property errors every problem of the file, each with the file name and the path or line
 */
class LangSourceException(val errors: List<String>) : Exception(errors.joinToString("\n"))

/**
 * Reads and checks the lang files of the build, with the rules of Atlantis' `LangFile`. A value that Atlantis skips at
 * runtime is an error here.
 */
object LangSources {

    /**
     * Reads a lang file and checks it. A byte order mark at the start and Windows line endings are ignored, also in
     * multi-line strings.
     *
     * @param toml the content of the file
     * @param fileName the name of the file, which starts each error and warning
     * @return the texts, groups and prefixes of the file
     * @throws LangSourceException with every error of the file, if the file is not valid TOML or fails a check
     */
    fun parse(toml: String, fileName: String): LangSource = LangSourceParser(fileName).parse(toml)

    /**
     * Makes the generated name of a key: each part between underscores, with its first letter in uppercase.
     *
     * @param key the key, such as `doesnt_exist`
     * @return the name, such as `DoesntExist`
     */
    fun pascal(key: String): String = key.split('_').filter { it.isNotEmpty() }.joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } }
}

/**
 * Reads one lang file, and collects its errors and warnings.
 *
 * @param fileName the name of the file, which starts each error and warning
 */
private class LangSourceParser(private val fileName: String) {

    private val errors = mutableListOf<String>()
    private val warnings = mutableListOf<String>()

    /**
     * Reads the file and checks it.
     *
     * @param toml the content of the file
     * @return the texts, groups and prefixes of the file
     * @throws LangSourceException if the file has an error
     */
    fun parse(toml: String): LangSource {
        val values = values(read(toml))
        var prefixes: LangPrefixTexts? = null
        val root = mutableListOf<LangNode>()
        for ((key, value) in values) {
            when {
                !KEY.matches(key) -> error(key, INVALID_KEY)
                key == PREFIXES -> prefixes = readPrefixes(value)
                else -> readValue(key, key, value, emptyList())?.let(root::add)
            }
        }

        if (PREFIXES !in values) {
            error(PREFIXES, "the table is missing. Add a [prefixes] table with prefix, success and warning.")
        }

        checkNames(root, emptyList())
        if (errors.isNotEmpty()) {
            throw LangSourceException(errors)
        }

        return LangSource(checkNotNull(prefixes), root, warnings)
    }

    /**
     * Parses the TOML of the file into a config that keeps the file order of every table.
     *
     * @param toml the content of the file
     * @return the config
     * @throws LangSourceException if the content is not valid TOML
     */
    private fun read(toml: String): UnmodifiableConfig {
        val reader = LangSourcePositionReader(toml.removePrefix(BYTE_ORDER_MARK).replace("\r\n", "\n"))
        val config = CommentedConfig.of({ LinkedHashMap<String, Any>() }, TomlFormat.instance())
        try {
            TomlParser().parse(reader, config, ParsingMode.REPLACE)
        } catch (e: ParsingException) {
            throw syntaxError(reader, e)
        } catch (e: IncompatibleIntermediaryLevelException) {
            throw syntaxError(reader, e)
        }

        return config
    }

    /**
     * Makes the error of a TOML syntax error, with the line at which the parser stopped.
     *
     * @param reader the reader that the parser used
     * @param cause the error of the parser
     * @return the exception to throw
     */
    private fun syntaxError(reader: LangSourcePositionReader, cause: RuntimeException): LangSourceException =
        LangSourceException(listOf("$fileName: line ${reader.line()}: ${cause.message}"))

    /**
     * Reads the `prefixes` table, which must hold the strings `prefix`, `success` and `warning` and no other keys.
     *
     * @param value the value of `prefixes`
     * @return the prefixes, or `null` if the table has an error
     */
    private fun readPrefixes(value: Any?): LangPrefixTexts? {
        if (value !is UnmodifiableConfig) {
            error(PREFIXES, "it is ${describe(value)}, not a table.")
            return null
        }

        val values = values(value)
        val texts = mutableMapOf<String, LangText>()
        for ((key, prefix) in values) {
            val path = "$PREFIXES.$key"
            when {
                key !in PREFIX_KEYS -> error(path, "prefixes can hold only prefix, success and warning.")
                prefix !is String -> error(path, "it is ${describe(prefix)}, not a string.")
                else -> texts[key] = LangText(checkText(path, prefix), null, null)
            }
        }

        PREFIX_KEYS.filter { it !in values }.forEach { error("$PREFIXES.$it", "the prefix is missing.") }
        val prefix = texts[PREFIX] ?: return null
        val success = texts[SUCCESS] ?: return null
        val warning = texts[WARNING] ?: return null

        return LangPrefixTexts(prefix, success, warning)
    }

    /**
     * Reads a value as a text, or as a group if it is a table that is not a text.
     *
     * @param path the path of the value
     * @param key the key of the value
     * @param value the value
     * @param enclosing the generated names of the groups that hold the value, from the top
     * @return the node, or `null` if the value has an error
     */
    private fun readValue(path: String, key: String, value: Any?, enclosing: List<String>): LangNode? = when {
        value is String -> LangItem(key, path, LangText(checkText(path, value), null, null))
        value is UnmodifiableConfig && isText(value) -> readText(path, key, value)
        value is UnmodifiableConfig -> readGroup(path, key, value, enclosing)
        else -> {
            error(path, "it is ${describe(value)}, not a string or a table.")
            null
        }
    }

    /**
     * Reads a table with a `message` and optional `article` and `plural`. Each must be a string.
     *
     * @param path the path of the table
     * @param key the key of the table
     * @param table the table
     * @return the text, or `null` if a field is not a string
     */
    private fun readText(path: String, key: String, table: UnmodifiableConfig): LangItem? {
        val fields = values(table)
        val texts = mutableMapOf<String, String>()
        for ((field, value) in fields) {
            val fieldPath = "$path.$field"
            if (value is String) {
                texts[field] = checkText(fieldPath, value)
            } else {
                error(fieldPath, "it is ${describe(value)}, not a string.")
            }
        }

        val message = texts[MESSAGE] ?: return null
        if (texts.size != fields.size) {
            return null
        }

        return LangItem(key, path, LangText(message, texts[ARTICLE], texts[PLURAL]))
    }

    /**
     * Reads each value of a group. A group must hold at least one value, and cannot hold the keys `message`,
     * `article` and `plural`.
     *
     * @param path the path of the group
     * @param key the key of the group
     * @param table the group
     * @param enclosing the generated names of the groups that hold the group, from the top
     * @return the group, or `null` if it is empty
     */
    private fun readGroup(path: String, key: String, table: UnmodifiableConfig, enclosing: List<String>): LangGroup? {
        val values = values(table)
        if (values.isEmpty()) {
            error(path, "the group is empty. Add a text or a group to it, or remove it.")
            return null
        }

        val names = enclosing + LangSources.pascal(key)
        val children = mutableListOf<LangNode>()
        for ((childKey, value) in values) {
            val childPath = "$path.$childKey"
            when {
                !KEY.matches(childKey) -> error(childPath, INVALID_KEY)
                childKey in TEXT_KEYS -> error(childPath, "a group cannot hold the key $childKey. A table with the key message is a text, and can hold only message, article and plural.")
                else -> readValue(childPath, childKey, value, names)?.let(children::add)
            }
        }

        checkNames(children, names)

        return LangGroup(key, path, children)
    }

    /**
     * Checks that the generated names of the nodes of one group are unique, and differ from the names of the groups
     * that hold them and from `MOD` and `PREFIXES`. Siblings are compared without case, so that no two class files
     * differ only in case. The other names are compared with case, as Java compares them.
     *
     * @param nodes the nodes of the group
     * @param enclosing the generated names of the groups that hold the nodes, from the top
     */
    private fun checkNames(nodes: List<LangNode>, enclosing: List<String>) {
        val seen = mutableMapOf<String, LangNode>()
        for (node in nodes) {
            val name = LangSources.pascal(node.key)
            val reserved = RESERVED_NAMES.firstOrNull { it == name }
            val sibling = seen.putIfAbsent(name.lowercase(), node)
            when {
                reserved != null -> error(node.path, "its name $name is the same as $reserved of the generated class. Change the key.")
                sibling != null -> error(node.path, "its name $name is the same as the name of ${sibling.path}. Change one of the keys.")
                name in enclosing -> error(node.path, "its name $name is the same as the name of a group that holds it. Change the key.")
            }
        }
    }

    /**
     * Checks a text for old placeholders, which are errors, and legacy codes, which are warnings.
     *
     * @param path the path of the text
     * @param text the text
     * @return the text
     */
    private fun checkText(path: String, text: String): String {
        val old = OLD_PLACEHOLDER.findAll(text).filter { it.groups[1] != null }.map { it.value }.toList()
        if (old.isNotEmpty()) {
            val verb = if (old.size == 1) "is an old placeholder" else "are old placeholders"
            error(path, "${old.joinToString(", ")} $verb. Use a named placeholder, such as %player%.")
        }

        val codes = legacyCodes(text)
        if (codes.isNotEmpty()) {
            val verb = if (codes.size == 1) "is a legacy code" else "are legacy codes"
            warnings += "$fileName: $path: ${codes.joinToString(", ")} $verb. Use a MiniMessage tag, such as <red>."
        }

        return text
    }

    /**
     * Records an error of the file.
     *
     * @param path the path of the value with the error
     * @param message the description of the error
     */
    private fun error(path: String, message: String) {
        errors += "$fileName: $path: $message"
    }

    companion object {

        private const val PREFIXES = "prefixes"
        private const val PREFIX = "prefix"
        private const val SUCCESS = "success"
        private const val WARNING = "warning"
        private const val MESSAGE = "message"
        private const val ARTICLE = "article"
        private const val PLURAL = "plural"
        private const val BYTE_ORDER_MARK = "\uFEFF"
        private const val LEGACY_CODES = "0123456789abcdefklmnorABCDEFKLMNOR"
        private const val INVALID_KEY = "a key must be lowercase letters, digits and underscores, and start with a letter."

        private val PREFIX_KEYS = listOf(PREFIX, SUCCESS, WARNING)
        private val TEXT_KEYS = setOf(MESSAGE, ARTICLE, PLURAL)
        private val RESERVED_NAMES = listOf("MOD", "PREFIXES")
        private val KEY = Regex("[a-z][a-z0-9_]*")
        private val OLD_PLACEHOLDER = Regex("%[a-z][a-z0-9_]*%|%(\\d+|[A-Za-z](?![A-Za-z0-9_]))")

        /**
         * Gets the values of a table by key, in file order. A table value is a config.
         *
         * @param table the table
         * @return the values by key
         */
        private fun values(table: UnmodifiableConfig): Map<String, Any?> = table.entrySet().associate { it.key to it.getRawValue<Any?>() }

        /**
         * Checks if a table is a text: it has a `message`, and its keys are only `message`, `article` and `plural`.
         *
         * @param table the table to check
         * @return `true` if the table is a text
         */
        private fun isText(table: UnmodifiableConfig): Boolean {
            val keys = values(table).keys

            return MESSAGE in keys && TEXT_KEYS.containsAll(keys)
        }

        /**
         * Finds the legacy codes in a text, from left to right, such as `&c`, `§l` or `&#FF0000`. `&&` is an escaped
         * `&`, not a code.
         *
         * @param text the text
         * @return each code as it is written
         */
        private fun legacyCodes(text: String): List<String> {
            val codes = mutableListOf<String>()
            var index = 0
            while (index < text.length - 1) {
                val c = text[index]
                val next = text[index + 1]
                if (c == '&' && next == '&') {
                    index += 2
                    continue
                }

                if ((c == '&' || c == '§') && next == '#' && text.length >= index + 8 && text.substring(index + 2, index + 8).all { Character.digit(it, 16) >= 0 }) {
                    codes += text.substring(index, index + 8)
                    index += 8
                    continue
                }

                if ((c == '&' || c == '§') && LEGACY_CODES.indexOf(next) >= 0) {
                    codes += text.substring(index, index + 2)
                    index += 2
                    continue
                }

                index++
            }

            return codes
        }

        /**
         * Names the TOML type of a value.
         *
         * @param value the value
         * @return the name of the type, with its article
         */
        private fun describe(value: Any?): String = when (value) {
            is String -> "a string"
            is Boolean -> "a boolean"
            is Number -> "a number"
            is TemporalAccessor -> "a date or time"
            is List<*> -> "an array"
            is UnmodifiableConfig -> "a table"
            else -> "a value of type ${value?.javaClass?.simpleName}"
        }
    }
}

/**
 * Reads a string and records how much of it was read, so that a TOML error can name its line.
 *
 * @param text the text to read
 */
private class LangSourcePositionReader(private val text: String) : Reader() {

    private var position = 0

    /**
     * Gets the line of the last character that the parser used. The last character read is not counted, as the parser
     * can read one character ahead, for example a line break.
     *
     * @return the line, starting at 1
     */
    fun line(): Int = text.substring(0, maxOf(0, position - 1)).count { it == '\n' } + 1

    /**
     * Reads one character.
     *
     * @return the character, or `-1` at the end of the text
     */
    override fun read(): Int = if (position < text.length) text[position++].code else -1

    /**
     * Reads characters into a part of a buffer.
     *
     * @param buffer the buffer to fill
     * @param offset the index in the buffer of the first character
     * @param length the most characters to read
     * @return the number of characters read, or `-1` at the end of the text
     */
    override fun read(buffer: CharArray, offset: Int, length: Int): Int {
        if (length == 0) {
            return 0
        }

        if (position >= text.length) {
            return -1
        }

        val count = minOf(length, text.length - position)
        text.toCharArray(buffer, offset, position, position + count)
        position += count

        return count
    }

    /**
     * Does nothing, as the text holds no resources.
     */
    override fun close() {
    }
}
