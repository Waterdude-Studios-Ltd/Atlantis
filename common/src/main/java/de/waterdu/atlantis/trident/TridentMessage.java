package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.trident.reload.AddonReloader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Holds a message about an addon as parts, and knows which parts are data, such as IDs, class names and versions.
 * {@code /atlantis trident} shows the data in white. The log and {@link AddonReloader.Result#messages()} use the
 * {@link #plain()} text. It loads no Minecraft class, because the early addon discovery uses it.
 *
 * @param parts the parts, in order
 */
public record TridentMessage(List<Part> parts) {

    private static final String PLACEHOLDER = "{}";

    /**
     * Creates the message with an immutable copy of the parts.
     *
     * @param parts the parts, in order
     */
    public TridentMessage {
        parts = List.copyOf(parts);
    }

    /**
     * Creates a message from a template. Each <code>{}</code> of the template becomes the next value: a
     * {@link TridentMessage} keeps its own parts, and any other value is data.
     *
     * @param template the text, with <code>{}</code> for each value
     * @param values the values
     * @return the message
     * @throws IllegalArgumentException if the template does not have one <code>{}</code> for each value
     */
    public static TridentMessage of(String template, Object... values) {
        var parts = new ArrayList<Part>();
        var start = 0;
        for (var value : values) {
            var index = template.indexOf(PLACEHOLDER, start);
            if (index < 0) {
                throw new IllegalArgumentException("The message '" + template + "' has fewer placeholders than values");
            }

            parts.add(new Part(template.substring(start, index), false));
            if (value instanceof TridentMessage message) {
                parts.addAll(message.parts);
            } else {
                parts.add(new Part(String.valueOf(value), true));
            }

            start = index + PLACEHOLDER.length();
        }

        if (template.indexOf(PLACEHOLDER, start) >= 0) {
            throw new IllegalArgumentException("The message '" + template + "' has more placeholders than values");
        }

        parts.add(new Part(template.substring(start), false));
        return new TridentMessage(parts);
    }

    /**
     * Creates a message without data. The text is not a template.
     *
     * @param text the text
     * @return the message
     */
    public static TridentMessage text(String text) {
        return new TridentMessage(List.of(new Part(text, false)));
    }

    /**
     * Joins values. The separator is not data. Each value is data, unless it is a {@link TridentMessage}.
     *
     * @param separator the text between two values
     * @param values the values
     * @return the message
     */
    public static TridentMessage join(String separator, Collection<?> values) {
        var parts = new ArrayList<Part>();
        for (var value : values) {
            if (!parts.isEmpty()) {
                parts.add(new Part(separator, false));
            }

            parts.addAll(TridentMessage.of(PLACEHOLDER, value).parts);
        }

        return new TridentMessage(parts);
    }

    /**
     * Writes a count with the singular or plural form of a noun. Only the count is data.
     *
     * @param count the count
     * @param singular the noun for a count of one
     * @param plural the noun for any other count
     * @return the message
     */
    public static TridentMessage count(long count, String singular, String plural) {
        return TridentMessage.of("{} " + (count == 1 ? singular : plural), count);
    }

    /**
     * Removes a period or an exclamation mark from the end, so that the message can be a part of another one.
     *
     * @return the message without its end mark
     */
    public TridentMessage withoutEndMark() {
        var last = this.parts.stream().filter(part -> !part.text().isEmpty()).toList();
        if (last.isEmpty() || !last.getLast().text().matches("(?s).*[.!]")) {
            return this;
        }

        var kept = new ArrayList<>(last);
        var end = kept.removeLast();
        kept.add(new Part(end.text().substring(0, end.text().length() - 1), end.data()));
        return new TridentMessage(kept);
    }

    /**
     * @return the message as one text
     */
    public String plain() {
        return this.parts.stream().map(Part::text).collect(Collectors.joining());
    }

    /**
     * @return the message as one text
     */
    @Override
    public String toString() {
        return this.plain();
    }

    /**
     * Holds a part of a message.
     *
     * @param text the text
     * @param data {@code true} if the text is data
     */
    public record Part(String text, boolean data) {}
}
