package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.adventure.Adventure;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Fills the placeholders of a text so that each value is a closed unit: the look that a value sets, with tags or
 * with legacy codes, ends where the value ends, and the value starts from the look of the text around it unless it
 * sets its own.
 * <p>
 * A value that has no tags and no legacy codes goes in as it is, so a text with only such values is the same as a
 * plain fill. Otherwise each value with a look goes in between {@code <atlantis_value>} and
 * {@code </atlantis_value>}, which end every tag that the value opened. The legacy codes of such a value, and of the
 * text if it has any, are read as tags first: a legacy code applies to the text up to the next code, also across
 * values, as the client shows it, and never to the text after the value that holds it. A {@code <reset>} in a value
 * resets to the look at the start of the value.
 */
final class FilledText {

    private static final String LEGACY_CODES = "0123456789abcdefklmnorABCDEFKLMNOR";
    private static final String DECORATIONS = "klmno";
    private static final String[] DECORATION_TAGS = {"obfuscated", "bold", "strikethrough", "underlined", "italic"};
    private static final Pattern STYLE_GROUP = Pattern.compile("[klmnorKLMNOR]*");
    private static final Pattern RESET = Pattern.compile("<(reset|r)>", Pattern.CASE_INSENSITIVE);
    private static final String OPEN_VALUE = "<" + Adventure.VALUE_TAG + ">";
    private static final String CLOSE_VALUE = "</" + Adventure.VALUE_TAG + ">";
    private static final String OPEN_LEGACY = "<" + Adventure.LEGACY_TAG + ">";
    private static final String CLOSE_LEGACY = "</" + Adventure.LEGACY_TAG + ">";

    private FilledText() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Fills the placeholders of a text in one pass from left to right, as {@link Placeholder#fill(String, Map)} does,
     * with each value as a closed unit.
     *
     * @param text the text
     * @param values the text of each value, by name
     * @return the filled text
     */
    static String fill(String text, Map<String, String> values) {
        var matcher = Placeholder.matcher(text);
        var styled = false;
        while (matcher.find()) {
            var value = values.get(matcher.group(1));
            if (value != null && FilledText.hasLook(value)) {
                styled = true;
                break;
            }
        }

        if (!styled) {
            return Placeholder.fill(text, values);
        }

        var template = new Converter();
        var legacyText = new Converter().convert(text).changed;
        var out = new StringBuilder();
        var end = 0;
        matcher.reset();
        while (matcher.find()) {
            var value = values.get(matcher.group(1));
            if (value == null) {
                continue;
            }

            var before = text.substring(end, matcher.start());
            out.append(legacyText ? template.convert(before).text() : before);
            out.append(FilledText.hasLook(value) ? FilledText.unit(value) : value);
            end = matcher.end();
        }

        var rest = text.substring(end);
        out.append(legacyText ? template.convert(rest).text() : rest);
        return out.toString();
    }

    /**
     * Checks if a value has a look of its own: a formatting tag or a legacy code.
     *
     * @param value the value
     * @return {@code true} if the value has a tag or a legacy code
     */
    static boolean hasLook(String value) {
        return new Converter().convert(value).changed || !Adventure.formatting().stripTags(value).equals(value);
    }

    /**
     * Makes a value a closed unit: its legacy codes become tags, a {@code <reset>} resets to the start of the value,
     * and the value tag ends everything that the value opened.
     *
     * @param value the value
     * @return the value between the value tags
     */
    private static String unit(String value) {
        var converted = new Converter().convert(value).text();
        return OPEN_VALUE + RESET.matcher(converted).replaceAll(CLOSE_VALUE + OPEN_VALUE) + CLOSE_VALUE;
    }

    /**
     * Reads legacy codes as tags, from left to right. One converter reads the parts of one text in order, so a code
     * applies up to the next code also across the parts. Escapes ({@code &&}, {@code \[}, {@code \<}, {@code \\})
     * and tags stay as they are.
     */
    private static final class Converter {

        private boolean open;
        private boolean changed;
        private final StringBuilder out = new StringBuilder();

        /**
         * Reads a part of the text.
         *
         * @param in the part
         * @return this converter
         */
        private Converter convert(String in) {
            this.out.setLength(0);
            var index = 0;
            while (index < in.length()) {
                var c = in.charAt(index);
                var next = index + 1 < in.length() ? in.charAt(index + 1) : '\0';
                if (c == '\\' && next != '\0') {
                    this.out.append(c).append(next);
                    index += 2;
                } else if (c == '&' && next == '&') {
                    this.out.append("&&");
                    index += 2;
                } else if ((c == '&' || c == '§') && next == '#') {
                    index = this.hex(in, index);
                } else if ((c == '&' || c == '§') && LEGACY_CODES.indexOf(next) >= 0) {
                    this.code(Character.toLowerCase(next));
                    index += 2;
                } else {
                    this.out.append(c);
                    index++;
                }
            }

            return this;
        }

        /**
         * @return the tags and the text of the last part
         */
        private String text() {
            return this.out.toString();
        }

        /**
         * Writes the tags of a vanilla code. A color code ends the look of the codes before it and turns the
         * decorations off, as the client does ({@code <atlantis_legacy:b>}).
         *
         * @param code the code, in lower case
         */
        private void code(char code) {
            this.changed = true;
            if (code == 'r') {
                this.close();
                return;
            }

            var decoration = DECORATIONS.indexOf(code);
            if (decoration >= 0) {
                this.begin(false);
                this.out.append('<').append(DECORATION_TAGS[decoration]).append('>');
                return;
            }

            this.close();
            this.out.append('<').append(Adventure.LEGACY_TAG).append(':').append(code).append('>');
            this.open = true;
        }

        /**
         * Writes the tags of a hex or gradient code and its style group, if the code is valid.
         *
         * @param in the text
         * @param index the index of the {@code &} of the code
         * @return the index after the code, or after the {@code &} if there is no valid code
         */
        private int hex(String in, int index) {
            var position = index + 2;
            var gradient = position < in.length() && in.charAt(position) == '@';
            if (gradient) {
                position++;
            }

            var first = FilledText.hexDigits(in, position);
            if (first == null) {
                this.out.append(in.charAt(index));
                return index + 1;
            }

            var colors = new StringBuilder("#").append(first);
            var count = 1;
            position += 6;
            while (gradient && position < in.length() && in.charAt(position) == '-') {
                var color = FilledText.hexDigits(in, position + 1);
                if (color == null) {
                    break;
                }

                colors.append(":#").append(color);
                count++;
                position += 7;
            }

            this.changed = true;
            this.begin(true);
            if (count == 1) {
                this.out.append('<').append(colors).append('>');
            } else {
                this.out.append("<gradient:").append(colors).append('>');
            }

            if (in.startsWith("[", position)) {
                var close = in.indexOf(']', position);
                if (close > 0 && STYLE_GROUP.matcher(in.substring(position + 1, close)).matches()) {
                    var codes = in.substring(position + 1, close);
                    if (!codes.isEmpty()) {
                        var styles = TextUtils.getStyleArray(codes);
                        for (var i = 0; i < styles.length; i++) {
                            this.out.append(styles[i] ? "<" : "<!").append(DECORATION_TAGS[i]).append('>');
                        }
                    }

                    position = close + 1;
                }
            }

            return position;
        }

        /**
         * Opens the tag of the look of a code.
         *
         * @param replace {@code true} to end the look of the codes before, as a color code does
         */
        private void begin(boolean replace) {
            if (replace) {
                this.close();
            }

            if (!this.open) {
                this.out.append(OPEN_LEGACY);
                this.open = true;
            }
        }

        /**
         * Ends the look of the codes before.
         */
        private void close() {
            if (this.open) {
                this.out.append(CLOSE_LEGACY);
                this.open = false;
            }
        }
    }

    /**
     * Reads 6 hex digits.
     *
     * @param in the text
     * @param start the index of the first digit
     * @return the digits in lower case, or {@code null} if there are not 6 hex digits at the index
     */
    private static @Nullable String hexDigits(String in, int start) {
        if (start + 6 > in.length()) {
            return null;
        }

        var digits = in.substring(start, start + 6);
        for (var c : digits.toCharArray()) {
            if (Character.digit(c, 16) < 0) {
                return null;
            }
        }

        return digits.toLowerCase(Locale.ROOT);
    }
}
