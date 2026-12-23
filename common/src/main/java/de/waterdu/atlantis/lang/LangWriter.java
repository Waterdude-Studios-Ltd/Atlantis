package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Placeholder;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Writes the lang file of an owner as TOML, with comments that show the placeholders and the defaults of the texts.
 * <p>
 * Top-level texts come first, then one table for each group that holds texts, in the order of its first text. A text
 * with an article or a plural is an inline table, and a text with a line break is a multi-line string.
 */
public final class LangWriter {

    private static final String HEADER_START = "# The texts of ";
    private static final String HEADER_END = """
            . Texts use MiniMessage tags. A %name% placeholder is filled in by the mod: keep it, or the
            # value is not shown. Atlantis rewrites this file and its comments when it loads; other comments are not kept.
            """;
    private static final Map<String, String> PREFIX_COMMENTS = Map.of(
            LangFile.PREFIX, "Put in front of information messages.",
            LangFile.SUCCESS, "Put in front of success messages.",
            LangFile.WARNING, "Put in front of warning and error messages."
    );
    private static final String MULTI_LINE_QUOTES = "\"\"\"";

    private LangWriter() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Writes the lang file of an owner. Each text gets a {@code Placeholders:} comment if its default has placeholders,
     * and a {@code Default:} comment if the owner changed it. This comment has the whole default as a TOML value, with
     * its article and plural, so that the owner can copy it behind the {@code =}. A prefix gets a comment that tells
     * what it is put in front of. A text without a default gets no comments.
     *
     * @param mod the ID of the mod that owns the texts
     * @param texts the text of each path, in the order to write them
     * @param defaults the default of each path
     * @param changed the paths whose text the owner changed
     * @return the content of the file
     */
    public static String write(String mod, SequencedMap<String, Message> texts, SequencedMap<String, Message> defaults, Set<String> changed) {
        var builder = new StringBuilder(HEADER_START).append(mod).append(HEADER_END);
        var groups = new LinkedHashMap<String, List<String>>();
        for (var path : texts.keySet()) {
            var dot = path.lastIndexOf('.');
            if (dot < 0) {
                builder.append('\n');
                writeEntry(builder, path, path, texts.get(path), defaults.get(path), changed.contains(path));
            } else {
                groups.computeIfAbsent(path.substring(0, dot), group -> new ArrayList<>()).add(path);
            }
        }

        for (var group : groups.entrySet()) {
            var name = group.getKey();
            builder.append("\n[").append(name).append("]\n");
            for (var path : group.getValue()) {
                writeEntry(builder, path, path.substring(name.length() + 1), texts.get(path), defaults.get(path), changed.contains(path));
            }
        }

        return builder.toString();
    }

    /**
     * Writes one text with its comments.
     *
     * @param builder the file written so far
     * @param path the path of the text
     * @param key the last key of the path
     * @param text the text
     * @param fallback the default of the text, or {@code null} if it has none
     * @param changed {@code true} if the owner changed the text
     */
    private static void writeEntry(StringBuilder builder, String path, String key, Message text, @Nullable Message fallback, boolean changed) {
        var prefixComment = PREFIX_COMMENTS.get(path);
        if (prefixComment != null) {
            builder.append("# ").append(prefixComment).append('\n');
        } else if (fallback != null) {
            var names = placeholders(fallback);
            if (!names.isEmpty()) {
                builder.append("# Placeholders: ").append(names).append('\n');
            }
        }

        if (fallback != null && changed) {
            builder.append("# Default: ").append(inline(fallback)).append('\n');
        }

        builder.append(key).append(" = ").append(value(text)).append('\n');
    }

    /**
     * Lists the placeholders of the text, the article and the plural of a message.
     *
     * @param message the message
     * @return each placeholder with its marks, such as {@code %player%}, in the order that they first occur, joined
     *     with {@code ", "}, or an empty string if the message has none
     */
    private static String placeholders(Message message) {
        var names = new LinkedHashSet<String>();
        names.addAll(Placeholder.names(message.text()));
        names.addAll(Placeholder.names(message.article()));
        names.addAll(Placeholder.names(message.plural()));

        return names.stream()
                .map(name -> "%" + name + "%")
                .collect(Collectors.joining(", "));
    }

    /**
     * Writes a message as a TOML value: a multi-line string if it has a line break and no article and no plural, or
     * else a value on one line.
     *
     * @param message the message
     * @return the TOML value
     */
    private static String value(Message message) {
        var multiLine = message.article().isEmpty() && message.plural().isEmpty() && message.text().indexOf('\n') >= 0;
        return multiLine ? multiLine(message.text()) : inline(message);
    }

    /**
     * Writes a message as a TOML value on one line: a string if it has no article and no plural, or else an inline
     * table.
     *
     * @param message the message
     * @return the TOML value
     */
    private static String inline(Message message) {
        if (message.article().isEmpty() && message.plural().isEmpty()) {
            return basic(message.text());
        }

        var table = new StringBuilder("{ message = ").append(basic(message.text()));
        if (!message.article().isEmpty()) {
            table.append(", article = ").append(basic(message.article()));
        }

        if (!message.plural().isEmpty()) {
            table.append(", plural = ").append(basic(message.plural()));
        }

        return table.append(" }").toString();
    }

    /**
     * Writes a text as a TOML basic string.
     *
     * @param text the text
     * @return the string with its quotes
     */
    private static String basic(String text) {
        var builder = new StringBuilder("\"");
        for (var i = 0; i < text.length(); i++) {
            builder.append(escape(text.charAt(i)));
        }

        return builder.append('"').toString();
    }

    /**
     * Writes a text as a TOML multi-line basic string. Line breaks and tabs stay as they are. A quote is escaped if two
     * quotes come before it or if it is the last character, so that no run of quotes closes the string.
     *
     * @param text the text
     * @return the string with its quotes, which starts with a line break that TOML does not read
     */
    private static String multiLine(String text) {
        var builder = new StringBuilder(MULTI_LINE_QUOTES).append('\n');
        var quotes = 0;
        for (var i = 0; i < text.length(); i++) {
            var character = text.charAt(i);
            if (character != '"') {
                quotes = 0;
                builder.append(character == '\n' || character == '\t' ? String.valueOf(character) : escape(character));
            } else if (quotes == 2 || i == text.length() - 1) {
                quotes = 0;
                builder.append("\\\"");
            } else {
                quotes++;
                builder.append('"');
            }
        }

        return builder.append(MULTI_LINE_QUOTES).toString();
    }

    /**
     * Escapes a character for a TOML basic string.
     *
     * @param character the character
     * @return the escape sequence, or the character itself if it needs none
     */
    private static String escape(char character) {
        return switch (character) {
            case '\\' -> "\\\\";
            case '"' -> "\\\"";
            case '\b' -> "\\b";
            case '\t' -> "\\t";
            case '\n' -> "\\n";
            case '\f' -> "\\f";
            case '\r' -> "\\r";
            default -> isControl(character) ? "\\u%04X".formatted((int) character) : String.valueOf(character);
        };
    }

    /**
     * Checks if a character is a control character.
     *
     * @param character the character
     * @return {@code true} for U+0000 to U+001F and U+007F
     */
    private static boolean isControl(char character) {
        return character < 0x20 || character == 0x7F;
    }
}
