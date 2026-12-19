package de.waterdu.atlantis.util.text;

import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names a placeholder of a text, such as {@code %player%}. A text writes the placeholder as its name between two
 * {@value #MARK} characters. Declare each name once as a constant, and fill it with {@link #with(Object)}:
 *
 * <pre>{@code
 * public static final Placeholder FACILITY = Placeholder.of("facility");
 *
 * // lang.toml, in [gym]: doesnt_exist = "%facility% does not exist"
 * Strings.Gym.DoesntExist.warning(FACILITY.with(name));
 * }</pre>
 *
 * @param name the name, in lower case, with {@code _} between words
 */
public record Placeholder(String name) {

    /**
     * The character before and after the name of a placeholder.
     */
    public static final char MARK = '%';

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
    private static final Pattern PLACEHOLDER = Pattern.compile(MARK + "(" + NAME.pattern() + ")" + MARK);

    /**
     * Creates a placeholder.
     *
     * @param name the name, in lower case, with {@code _} between words
     * @throws IllegalArgumentException if the name does not start with a letter from {@code a} to {@code z}, or has a
     *     character that is not such a letter, a digit or {@code _}
     */
    public Placeholder {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("A placeholder name is lower case letters, digits and _, and starts with a letter: " + name);
        }
    }

    /**
     * Creates a placeholder.
     *
     * @param name the name, in lower case, with {@code _} between words, such as {@code leader_title}
     * @return the placeholder
     * @throws IllegalArgumentException if the name is not valid
     */
    public static Placeholder of(String name) {
        return new Placeholder(name);
    }

    /**
     * Gives this placeholder a value for one fill.
     *
     * @param value the value. A Minecraft {@link Component} goes in as its plain text, without its style. Any other
     *     value goes in as {@link String#valueOf(Object)} gives it: a {@link Text} as its raw value with its color codes
     *     and tags, and {@code null} as {@code null}. The value is not escaped: pass the text of a player through
     *     {@link TextUtils#escape(String)} first.
     * @return the value of this placeholder
     */
    public Value with(@Nullable Object value) {
        return new Value(this, value);
    }

    /**
     * @return the placeholder as a text writes it, such as {@code %player%}
     */
    @Override
    public String toString() {
        return MARK + this.name + MARK;
    }

    /**
     * Lists the names of the placeholders of a text, in the order that they first occur. A placeholder is a valid name
     * between two {@value #MARK} characters, read from left to right, so {@code %player%s} holds {@code player}.
     *
     * @param text the text
     * @return the names, without the {@value #MARK} characters
     */
    public static Set<String> names(String text) {
        var names = new LinkedHashSet<String>();
        var matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /**
     * Fills the placeholders of a text in one pass from left to right. A placeholder whose name has a value is
     * replaced. Any other placeholder stays as it is. A value is never read again, so a placeholder in a value stays
     * text. {@link TextUtils#format(String, Value...)} and {@code Command} use this method; addons use those.
     *
     * @param text the text
     * @param values the text of each value, by name
     * @return the filled text
     */
    @ApiStatus.Internal
    public static String fill(String text, Map<String, String> values) {
        if (values.isEmpty()) {
            return text;
        }

        return PLACEHOLDER.matcher(text).replaceAll(match -> Matcher.quoteReplacement(values.getOrDefault(match.group(1), match.group())));
    }

    /**
     * Finds the placeholders of a text. Group 1 of each match is the name.
     *
     * @param text the text
     * @return a matcher of the placeholders of the text
     */
    static Matcher matcher(String text) {
        return PLACEHOLDER.matcher(text);
    }

    /**
     * Holds the value of a placeholder for one fill. Make it with {@link Placeholder#with(Object)}.
     *
     * @param placeholder the placeholder
     * @param value the value
     */
    public record Value(Placeholder placeholder, @Nullable Object value) {

        /**
         * @return the text that the value puts in place of the placeholder: the plain text of a Minecraft
         *     {@link Component}, else {@link String#valueOf(Object)}
         */
        public String text() {
            return this.value instanceof Component component ? component.getString() : String.valueOf(this.value);
        }
    }
}
