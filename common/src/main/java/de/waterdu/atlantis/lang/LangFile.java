package de.waterdu.atlantis.lang;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.IncompatibleIntermediaryLevelException;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.core.io.ParsingMode;
import com.electronwill.nightconfig.toml.TomlFormat;
import com.electronwill.nightconfig.toml.TomlParser;
import de.waterdu.atlantis.file.Message;
import org.jspecify.annotations.Nullable;

import java.io.Reader;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Holds the texts of a TOML lang file, by their paths. A path is the keys of a text joined with {@code .}, such as
 * {@code gym.doesnt_exist}.
 * <p>
 * A text is a string, or a table with a string {@code message} and optional string {@code article} and
 * {@code plural}. Any other table is a group. The top-level table {@code prefixes} holds the three prefixes.
 */
public final class LangFile {

    /**
     * The path of the lang file in the jar of a mod or an addon.
     */
    public static final String PATH = "META-INF/atlantis/lang.toml";
    /**
     * The name of the lang file of the owner, in the config folder of the mod.
     */
    public static final String OWNER_FILE = "lang.toml";
    /**
     * The name of the old JSON lang file of the owner, in the config folder of the mod. Atlantis does not read it.
     */
    public static final String OLD_OWNER_FILE = "lang.json";
    /**
     * The name of the file that records the defaults of the last lang file, in the config folder of the mod.
     */
    public static final String DEFAULTS_RECORD = ".lang.defaults.json";
    /**
     * The path of the neutral prefix.
     */
    public static final String PREFIX = "prefixes.prefix";
    /**
     * The path of the prefix of a success.
     */
    public static final String SUCCESS = "prefixes.success";
    /**
     * The path of the prefix of a warning.
     */
    public static final String WARNING = "prefixes.warning";

    private static final String PREFIXES = "prefixes";
    private static final List<String> PREFIX_PATHS = List.of(PREFIX, SUCCESS, WARNING);
    private static final String MESSAGE = "message";
    private static final String ARTICLE = "article";
    private static final String PLURAL = "plural";
    private static final Set<String> MESSAGE_KEYS = Set.of(MESSAGE, ARTICLE, PLURAL);
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*");
    private static final char BYTE_ORDER_MARK = '\uFEFF';

    private final SequencedMap<String, Message> entries;
    private final List<String> problems;

    /**
     * Creates a lang file from the texts and problems that {@link #parse(String)} found.
     *
     * @param entries the texts by path, in file order
     * @param problems the values that were skipped
     */
    private LangFile(SequencedMap<String, Message> entries, List<String> problems) {
        this.entries = Collections.unmodifiableSequencedMap(entries);
        this.problems = List.copyOf(problems);
    }

    /**
     * Reads a TOML lang file. A byte order mark at the start and Windows line endings are ignored, also in multi-line
     * strings. A value that is not a text is skipped and recorded as a problem.
     *
     * @param toml the content of the file
     * @return the lang file
     * @throws ParseException if the content is not valid TOML
     */
    public static LangFile parse(String toml) throws ParseException {
        var text = !toml.isEmpty() && toml.charAt(0) == BYTE_ORDER_MARK ? toml.substring(1) : toml;
        var reader = new PositionReader(text.replace("\r\n", "\n"));
        var config = CommentedConfig.of(LinkedHashMap::new, TomlFormat.instance());
        try {
            new TomlParser().parse(reader, config, ParsingMode.REPLACE);
        } catch (ParsingException | IncompatibleIntermediaryLevelException e) {
            throw new ParseException(reader.line(), e);
        }

        var entries = new LinkedHashMap<String, Message>();
        var problems = new ArrayList<String>();
        for (var entry : config.entrySet()) {
            var key = entry.getKey();
            Object value = entry.getRawValue();
            if (!KEY.matcher(key).matches()) {
                problems.add(invalidKey(key));
            } else if (key.equals(PREFIXES)) {
                readPrefixes(value, entries, problems);
            } else {
                readValue(key, value, entries, problems);
            }
        }

        return new LangFile(entries, problems);
    }

    /**
     * Gets every text of this file, the three prefixes included.
     *
     * @return an unmodifiable map of the texts by path, in file order
     */
    public SequencedMap<String, Message> entries() {
        return this.entries;
    }

    /**
     * Gets the values that were skipped because their key or type is not valid.
     *
     * @return one line for each skipped value
     */
    public List<String> problems() {
        return this.problems;
    }

    /**
     * Lists the paths that are in one of the two files but not in the other. A missing file has no paths.
     *
     * @param current the first file, or {@code null} if there is none
     * @param next the second file, or {@code null} if there is none
     * @return the paths in sorted order
     */
    public static List<String> addedOrRemoved(@Nullable LangFile current, @Nullable LangFile next) {
        var currentPaths = current == null ? Set.<String>of() : current.entries.keySet();
        var nextPaths = next == null ? Set.<String>of() : next.entries.keySet();
        var paths = new TreeSet<String>();
        currentPaths.stream().filter(path -> !nextPaths.contains(path)).forEach(paths::add);
        nextPaths.stream().filter(path -> !currentPaths.contains(path)).forEach(paths::add);

        return List.copyOf(paths);
    }

    /**
     * Reads the three prefixes. Each must be a string.
     *
     * @param value the value of {@code prefixes}
     * @param entries the texts read so far
     * @param problems the problems found so far
     */
    private static void readPrefixes(Object value, SequencedMap<String, Message> entries, List<String> problems) {
        if (!(value instanceof UnmodifiableConfig prefixes)) {
            problems.add(wrongType(PREFIXES, value, "a table"));
            return;
        }

        for (var entry : prefixes.entrySet()) {
            var path = PREFIXES + "." + entry.getKey();
            Object prefix = entry.getRawValue();
            if (!PREFIX_PATHS.contains(path)) {
                problems.add("Skipped " + path + ": prefixes holds only prefix, success and warning.");
            } else if (prefix instanceof String string) {
                entries.put(path, Message.of(string));
            } else {
                problems.add(wrongType(path, prefix, "a string"));
            }
        }
    }

    /**
     * Reads a value as a text, or as a group if it is a table that is not a text.
     *
     * @param path the path of the value
     * @param value the value
     * @param entries the texts read so far
     * @param problems the problems found so far
     */
    private static void readValue(String path, Object value, SequencedMap<String, Message> entries, List<String> problems) {
        if (value instanceof String string) {
            entries.put(path, Message.of(string));
        } else if (value instanceof UnmodifiableConfig table && isMessage(table)) {
            entries.put(path, toMessage(table));
        } else if (value instanceof UnmodifiableConfig table && !table.isEmpty() && MESSAGE_KEYS.containsAll(table.valueMap().keySet())) {
            problems.add(brokenMessage(path, table));
        } else if (value instanceof UnmodifiableConfig group) {
            readGroup(path, group, entries, problems);
        } else {
            problems.add(wrongType(path, value, "a text"));
        }
    }

    /**
     * Reads each value of a group. The keys {@code message}, {@code article} and {@code plural} are problems in a
     * group.
     *
     * @param path the path of the group
     * @param group the group
     * @param entries the texts read so far
     * @param problems the problems found so far
     */
    private static void readGroup(String path, UnmodifiableConfig group, SequencedMap<String, Message> entries, List<String> problems) {
        for (var entry : group.entrySet()) {
            var key = entry.getKey();
            var childPath = path + "." + key;
            if (!KEY.matcher(key).matches()) {
                problems.add(invalidKey(childPath));
            } else if (MESSAGE_KEYS.contains(key)) {
                problems.add("Skipped " + childPath + ": a group cannot hold message, article or plural.");
            } else {
                readValue(childPath, entry.getRawValue(), entries, problems);
            }
        }
    }

    /**
     * Checks if a table is a text: it has a {@code message}, and its keys are only {@code message}, {@code article}
     * and {@code plural}, each with a string.
     *
     * @param table the table to check
     * @return {@code true} if the table is a text
     */
    private static boolean isMessage(UnmodifiableConfig table) {
        var hasMessage = false;
        for (var entry : table.entrySet()) {
            if (!MESSAGE_KEYS.contains(entry.getKey()) || !(entry.getRawValue() instanceof String)) {
                return false;
            }

            hasMessage |= entry.getKey().equals(MESSAGE);
        }

        return hasMessage;
    }

    /**
     * Describes a table that was skipped, although its keys are only those of a text: a value is not a string, or there
     * is no {@code message}.
     *
     * @param path the path of the table
     * @param table the table
     * @return the problem line
     */
    private static String brokenMessage(String path, UnmodifiableConfig table) {
        for (var entry : table.entrySet()) {
            Object value = entry.getRawValue();
            if (!(value instanceof String)) {
                return "Skipped " + path + ": its " + entry.getKey() + " is " + describe(value) + ", not a string.";
            }
        }

        return "Skipped " + path + ": it has no message.";
    }

    /**
     * Makes a message from a table that {@link #isMessage(UnmodifiableConfig)} accepts.
     *
     * @param table the table
     * @return the message with its article and plural
     */
    private static Message toMessage(UnmodifiableConfig table) {
        String message = table.getRaw(List.of(MESSAGE));
        String article = table.getRaw(List.of(ARTICLE));
        String plural = table.getRaw(List.of(PLURAL));

        return Message.of(message)
                .withArticle(article == null ? "" : article)
                .withPlural(plural == null ? "" : plural);
    }

    /**
     * Describes a value that was skipped because of its type.
     *
     * @param path the path of the value
     * @param value the value
     * @param expected the type that the value must have, such as {@code "a text"}
     * @return the problem line
     */
    private static String wrongType(String path, Object value, String expected) {
        return "Skipped " + path + ": it is " + describe(value) + ", not " + expected + ".";
    }

    /**
     * Describes a value that was skipped because its key is not valid.
     *
     * @param path the path of the value
     * @return the problem line
     */
    private static String invalidKey(String path) {
        return "Skipped \"" + path + "\": a key must be lowercase letters, digits and underscores, and start with a letter.";
    }

    /**
     * Names the TOML type of a value.
     *
     * @param value the value
     * @return the name of the type, with its article
     */
    private static String describe(Object value) {
        return switch (value) {
            case String ignored -> "a string";
            case Boolean ignored -> "a boolean";
            case Number ignored -> "a number";
            case TemporalAccessor ignored -> "a date or time";
            case List<?> ignored -> "an array";
            case UnmodifiableConfig ignored -> "a table";
            default -> "a value of type " + value.getClass().getSimpleName();
        };
    }

    /**
     * Signals that a lang file is not valid TOML.
     */
    public static final class ParseException extends Exception {

        /**
         * Creates the exception.
         *
         * @param line the line of the file at which the parser stopped, starting at 1. The error can be earlier: for
         *     a string that is not closed, it is the last line.
         * @param cause the error of the TOML parser
         */
        private ParseException(int line, RuntimeException cause) {
            super("At or before line " + line + ": " + cause.getMessage(), cause);
        }
    }

    /**
     * Reads a string and records how much of it was read, so that a TOML error can name its line.
     */
    private static final class PositionReader extends Reader {

        private final String text;
        private int position;

        /**
         * Creates a reader of the text.
         *
         * @param text the text to read
         */
        private PositionReader(String text) {
            this.text = text;
        }

        /**
         * Gets the line of the last character that the parser used. The last character read is not counted, as the
         * parser can read one character ahead, for example a line break.
         *
         * @return the line, starting at 1
         */
        private int line() {
            var end = Math.max(0, this.position - 1);

            return (int) this.text.substring(0, end).chars().filter(character -> character == '\n').count() + 1;
        }

        /**
         * Reads one character.
         *
         * @return the character, or {@code -1} at the end of the text
         */
        @Override
        public int read() {
            return this.position < this.text.length() ? this.text.charAt(this.position++) : -1;
        }

        /**
         * Reads characters into a part of a buffer.
         *
         * @param buffer the buffer to fill
         * @param offset the index in the buffer of the first character
         * @param length the most characters to read
         * @return the number of characters read, or {@code -1} at the end of the text
         */
        @Override
        public int read(char[] buffer, int offset, int length) {
            if (length == 0) {
                return 0;
            }

            if (this.position >= this.text.length()) {
                return -1;
            }

            var count = Math.min(length, this.text.length() - this.position);
            this.text.getChars(this.position, this.position + count, buffer, offset);
            this.position += count;

            return count;
        }

        /**
         * Does nothing, as the text holds no resources.
         */
        @Override
        public void close() {
        }
    }
}
