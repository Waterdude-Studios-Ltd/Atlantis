package de.waterdu.atlantis.util.text;

import com.google.common.base.CharMatcher;
import com.google.common.collect.Sets;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.placeholder.AtlantisPlaceholderProxy;
import de.waterdu.atlantis.util.text.adventure.Adventure;
import net.kyori.adventure.text.ComponentLike;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.util.Mth;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Formats, colorizes, converts and joins text and components.
 */
public final class TextUtils {

    /**
     * Prefix of the numbered placeholders that {@link #format(String, Object...)} replaces, for example {@code %1}.
     */
    public static final String PLACEHOLDER_CHAR = "%";
    /**
     * Color code prefix that {@link #colorize(String)} accepts and converts to {@link #TRUE_COLOR_CHAR}.
     */
    public static final String COLOR_CHAR = "&";
    /**
     * Minecraft's own formatting code prefix.
     */
    public static final String TRUE_COLOR_CHAR = "§";
    /**
     * Marks a hex color code, for example {@code &#RRGGBB}.
     */
    public static final String HEX_CHAR = "#";
    /**
     * Marks a gradient color code, for example {@code &#@RRGGBB-RRGGBB}.
     */
    public static final String GRADIENT_CHAR = "@";
    public static final String HEX_PATTERN = TextUtils.TRUE_COLOR_CHAR + TextUtils.HEX_CHAR;
    public static final String GRADIENT_PATTERN = TextUtils.HEX_PATTERN + TextUtils.GRADIENT_CHAR;
    /**
     * {@link String#format} pattern that turns red, green and blue values from 0 to 255 into a hex color.
     */
    public static final String COLOR_FORMAT = "#%02x%02x%02x";
    public static final Pattern NON_ALPHANUMERIC_PATTERN = Pattern.compile("[^a-zA-Z0-9]");
    /**
     * Style array with every style off. This array is shared, so do not modify it.
     *
     * @see #getStyleArray(String)
     */
    public static final boolean[] NO_STYLE = new boolean[]{false, false, false, false, false};
    private static final Set<String> DO_NOT_CAPITALIZE = Sets.newHashSet("the", "a", "of", "and", "for", "nor", "but", "or", "yet", "so");

    private TextUtils() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Fills the placeholders of a text, as {@link #format(String, Placeholder.Value...)} does.
     *
     * @param in the text that holds the placeholders, such as {@code %player%}. Only its raw value is read.
     * @param values the value of each placeholder, made with {@link Placeholder#with(Object)}
     * @return a new mutable {@link Text}, without the raw, translatable and MiniMessage flags
     */
    public static Text format(Text in, Placeholder.Value... values) {
        return TextUtils.format(in.get(), values);
    }

    /**
     * Fills the placeholders of a text, such as {@code %player%}, in one pass from left to right.
     * <ul>
     *     <li>A placeholder whose name has a value is replaced by the text of the value. See
     *     {@link Placeholder#with(Object)}. If two values have the same name, the last one counts.</li>
     *     <li>A placeholder without a value stays as it is, so a placeholder of a placeholder mod can be filled
     *     later.</li>
     *     <li>A value is never read again, so a placeholder in a value stays text. The value is not escaped: color
     *     codes and tags in it apply. Pass the text of a player through {@link #escape(String)} first.</li>
     *     <li>A value whose name the text does not have is left out, and logged at the debug level.</li>
     * </ul>
     *
     * <pre>{@code
     * TextUtils.format("%player% has %points% points", PLAYER.with("Steve"), POINTS.with(5)); // Steve has 5 points
     * }</pre>
     *
     * @param in the text that holds the placeholders
     * @param values the value of each placeholder, made with {@link Placeholder#with(Object)}
     * @return a new mutable {@link Text}, without the raw, translatable and MiniMessage flags
     */
    public static Text format(String in, Placeholder.Value... values) {
        if (values.length == 0) {
            return Text.of(in);
        }

        var texts = new HashMap<String, String>();
        for (var value : values) {
            texts.put(value.placeholder().name(), value.text());
        }

        var names = Placeholder.names(in);
        for (var name : texts.keySet()) {
            if (!names.contains(name)) {
                AtlantisLogger.debug("The text '{}' has no placeholder {}", in, Placeholder.of(name));
            }
        }

        return Text.of(Placeholder.fill(in, texts));
    }

    /**
     * Replaces {@code %1}, {@code %2} and so on with the matching argument.
     *
     * @param in the text that contains the placeholders
     * @param args the values for each placeholder, starting at {@code %1}. Components lose their styling.
     * @return a new {@link Text}
     */
    public static Text format(Text in, Object... args) {
        return TextUtils.format(in.get(), args);
    }

    /**
     * Replaces {@code %1}, {@code %2} and so on with the matching argument, in one pass from left to right. A value
     * that holds a placeholder is not changed again, so player text cannot pull in other arguments. A placeholder
     * number is read with as many digits as give an argument, so {@code %10} is argument 10 if there are 10 arguments,
     * and argument 1 followed by {@code 0} if not. Color codes in the values still apply; pass player text through
     * {@link #escape(String)} first.
     *
     * @param in the text that contains the placeholders
     * @param args the values for each placeholder, starting at {@code %1}. Components lose their styling.
     * @return a new {@link Text}
     */
    public static Text format(String in, Object... args) {
        if (args.length == 0) {
            return Text.of(in);
        }

        var out = new StringBuilder(in.length());
        var i = 0;
        while (i < in.length()) {
            var c = in.charAt(i);
            if (c == '%') {
                var digits = i + 1;
                while (digits < in.length() && Character.isDigit(in.charAt(digits))) {
                    digits++;
                }

                var used = TextUtils.argumentEnd(in, i + 1, digits, args.length);
                if (used > i + 1) {
                    var arg = args[Integer.parseInt(in.substring(i + 1, used)) - 1];
                    out.append(arg instanceof Component component ? component.getString() : String.valueOf(arg));
                    i = used;
                    continue;
                }
            }

            out.append(c);
            i++;
        }

        return Text.of(out.toString());
    }

    /**
     * Finds the longest run of digits from {@code start} that is the number of an argument.
     *
     * @param in the text
     * @param start the index of the first digit
     * @param end the index after the last digit
     * @param count the number of arguments
     * @return the index after the digits of the argument number, or {@code start} if no run is a valid number
     */
    private static int argumentEnd(String in, int start, int end, int count) {
        for (var stop = Math.min(end, start + 9); stop > start; stop--) {
            var number = Integer.parseInt(in.substring(start, stop));
            if (number >= 1 && number <= count) {
                return stop;
            }
        }
        return start;
    }

    /**
     * Escapes text so that {@link #compile(String)} shows it as it is, alone and after tags and color codes: each
     * {@code \} becomes {@code \\}, each {@code &} becomes {@code &&}, each formatting tag such as {@code <red>} becomes
     * {@code \<red>}, and each {@code [} becomes {@code \[}, so that the text cannot start a style group after a color
     * code. Use it for text that players can change, such as names, before it is put into a message. A {@code §} stays
     * formatting, because a client reads it as formatting in any text.
     *
     * @param in the text to escape
     * @return the escaped text
     */
    public static String escape(String in) {
        var escaped = Adventure.formatting().escapeTags(in.replace("\\", "\\\\").replace(TextUtils.COLOR_CHAR, TextUtils.COLOR_CHAR + TextUtils.COLOR_CHAR));
        return escaped.replace("[", "\\[");
    }

    /**
     * Turns a string with color codes and Adventure formatting tags into a component. {@link Text#compile()} uses it.
     * <ul>
     *     <li>A string without formatting tags is colorized with {@link #colorize(String)}, as before tags were
     *     supported.</li>
     *     <li>Otherwise, the tags of {@link Adventure#formatting()} are parsed first, for example {@code <red>},
     *     {@code <bold>} or {@code <gradient:red:blue>}, and the color codes in the text between the tags are
     *     colorized. A color code applies up to the next tag. Other tags, such as {@code <click>}, stay text.</li>
     *     <li>{@code \<red>} is a literal {@code <red>}. See {@link #escape(String)}.</li>
     * </ul>
     *
     * @param in the string to compile
     * @return the component
     */
    public static MutableComponent compile(String in) {
        if (!TextUtils.hasFormattingTags(in)) {
            return TextUtils.colorize(in);
        }
        return TextUtils.colorizeText(Adventure.toNative(Adventure.formatting().deserialize(in)));
    }

    /**
     * Checks whether a string holds a formatting tag, or an escaped one such as {@code \<red>}.
     *
     * @param in the string to check
     * @return {@code true} if the string holds a formatting tag
     */
    private static boolean hasFormattingTags(String in) {
        if (in.indexOf('<') < 0) {
            return false;
        }

        var unescaped = in.replace("\\<", "<");
        return !Adventure.formatting().stripTags(unescaped).equals(unescaped);
    }

    /**
     * Colorizes the color codes in the literal text of a component and its siblings. A literal with codes becomes an
     * empty component with the style of the literal, which holds the colorized text.
     *
     * @param component the component
     * @return a new component with the codes colorized
     */
    private static MutableComponent colorizeText(Component component) {
        MutableComponent result;
        if (component.getContents() instanceof PlainTextContents plain && TextUtils.hasColorCodes(plain.text())) {
            var scanner = new ColorScanner(plain.text(), false);
            scanner.scan();
            result = Component.empty().withStyle(component.getStyle()).append(scanner.root);
        } else {
            result = MutableComponent.create(component.getContents()).withStyle(component.getStyle());
        }

        for (var sibling : component.getSiblings()) {
            result.append(TextUtils.colorizeText(sibling));
        }

        return result;
    }

    /**
     * Checks whether a string can hold a color code, or an escaped bracket that {@link #colorize(String)} reads.
     *
     * @param in the string to check
     * @return {@code true} if the string holds {@code &}, {@code §} or {@code \[}
     */
    private static boolean hasColorCodes(String in) {
        return in.contains(TextUtils.COLOR_CHAR) || in.contains(TextUtils.TRUE_COLOR_CHAR) || in.contains("\\[");
    }

    /**
     * Turns a string with color codes into a component. Codes can start with {@code &} or {@code §}.
     * <ul>
     *     <li>{@code &a}, {@code &l} and the other vanilla codes ({@code 0-9}, {@code a-f}, {@code k-o} and {@code r},
     *     in any case) stay as legacy formatting.</li>
     *     <li>{@code &&} is a literal {@code &}. A {@code &} before any other character is a literal {@code &}.</li>
     *     <li>{@code &#RRGGBB} colors the text up to the next code. {@code &#} before anything other than 6 hex
     *     digits is literal text.</li>
     *     <li>{@code &#@RRGGBB-RRGGBB[-RRGGBB...]} spreads a gradient over the text up to the next code. Each
     *     {@code -} that is followed by 6 hex digits adds a color; the first other {@code -} is text. With one color,
     *     the text has that color.</li>
     *     <li>Directly after a hex or gradient code, brackets that hold only style codes ({@code k}, {@code l},
     *     {@code m}, {@code n}, {@code o} and {@code r}, in any case), for example {@code &#FF0000[lo]}, set the styles
     *     of the colored text. See {@link #getStyleArray(String)}. Empty brackets set no styles. Other brackets are
     *     text.</li>
     *     <li>{@code \[} is a literal {@code [}, and {@code \\} a literal {@code \}, as in MiniMessage. In the text
     *     between the tags of {@link #compile(String)}, MiniMessage has read {@code \\} already.</li>
     * </ul>
     * The result is an empty component with one child for each part, so {@code §r} resets to an empty style.
     *
     * @param in the string to colorize
     * @return the colorized component, which is empty if there is no text
     */
    public static MutableComponent colorize(String in) {
        var scanner = new ColorScanner(in, true);
        scanner.scan();
        return scanner.root;
    }

    /**
     * Reads 6 hex digits as an RGB color.
     *
     * @param in the text
     * @param start the index of the first digit
     * @return the color, or {@code -1} if there are not 6 hex digits at the index
     */
    private static int readHexColor(String in, int start) {
        if (start + 6 > in.length()) {
            return -1;
        }

        var color = 0;
        for (var i = start; i < start + 6; i++) {
            var digit = Character.digit(in.charAt(i), 16);
            if (digit < 0) {
                return -1;
            }

            color = (color << 4) | digit;
        }

        return color;
    }

    /**
     * Gets the color of one character of a gradient. The colors are spread evenly over the characters: the first
     * character has the first color, and the last character has the last color.
     *
     * @param colors the colors of the gradient, as RGB values
     * @param index the index of the character
     * @param count the number of characters
     * @return the RGB value of the character
     */
    static int gradientColor(int[] colors, int index, int count) {
        if (colors.length == 1 || count <= 1) {
            return colors[0];
        }

        var scaled = (double) index / (count - 1) * (colors.length - 1);
        var segment = Math.min((int) Math.floor(scaled), colors.length - 2);
        var progress = scaled - segment;
        var from = colors[segment];
        var to = colors[segment + 1];
        var color = 0;
        for (var shift = 16; shift >= 0; shift -= 8) {
            var a = (from >> shift) & 0xFF;
            var b = (to >> shift) & 0xFF;
            var channel = Mth.clamp((int) Math.round(a + (b - a) * progress), 0, 255);
            color |= channel << shift;
        }

        return color;
    }

    /**
     * Reads a string with color codes from left to right and builds the children of an empty component. See
     * {@link #colorize(String)}.
     */
    private static final class ColorScanner {

        private static final String LEGACY_CODES = "0123456789abcdefklmnorABCDEFKLMNOR";
        private static final Pattern STYLE_GROUP = Pattern.compile("[klmnorKLMNOR]*");

        private final String in;
        private final boolean backslashes;
        private final MutableComponent root = Component.empty();
        private final StringBuilder text = new StringBuilder();
        private int @Nullable [] colors;
        private boolean @Nullable [] styles;
        private int index;

        /**
         * Creates a scanner for the string.
         *
         * @param in the string with color codes
         * @param backslashes {@code true} to read {@code \\} as one back slash, as MiniMessage does. Literal text that
         *     MiniMessage already read has its back slashes as they are.
         */
        private ColorScanner(String in, boolean backslashes) {
            this.in = in;
            this.backslashes = backslashes;
        }

        /**
         * Reads the whole string and adds its parts to the root.
         */
        private void scan() {
            while (this.index < this.in.length()) {
                var c = this.in.charAt(this.index);
                if ((c == '&' || c == '§') && this.index + 1 < this.in.length()) {
                    var next = this.in.charAt(this.index + 1);
                    if (c == '&' && next == '&') {
                        this.text.append('&');
                        this.index += 2;
                        continue;
                    }

                    if (next == '#' && this.readColorCode()) {
                        continue;
                    }
                }

                if (c == '\\' && this.index + 1 < this.in.length() && (this.in.charAt(this.index + 1) == '[' || this.backslashes && this.in.charAt(this.index + 1) == '\\')) {
                    this.text.append(this.in.charAt(this.index + 1));
                    this.index += 2;
                    continue;
                }

                if ((c == '&' || c == '§') && this.index + 1 < this.in.length()) {
                    var next = this.in.charAt(this.index + 1);

                    if (LEGACY_CODES.indexOf(next) >= 0) {
                        this.flush();
                        this.colors = null;
                        this.styles = null;
                        this.text.append('§').append(next);
                        this.index += 2;
                        continue;
                    }
                }

                this.text.append(c);
                this.index++;
            }

            this.flush();
        }

        /**
         * Reads a hex or gradient code at the current index, and the style group after it.
         *
         * @return {@code true} if there is a valid code at the index. Then the index is after the code.
         */
        private boolean readColorCode() {
            var position = this.index + 2;
            var gradient = position < this.in.length() && this.in.charAt(position) == '@';
            if (gradient) {
                position++;
            }

            var first = TextUtils.readHexColor(this.in, position);
            if (first < 0) {
                return false;
            }

            var read = new ArrayList<Integer>();
            read.add(first);
            position += 6;
            while (gradient && position < this.in.length() && this.in.charAt(position) == '-') {
                var color = TextUtils.readHexColor(this.in, position + 1);
                if (color < 0) {
                    break;
                }

                read.add(color);
                position += 7;
            }

            this.flush();
            this.colors = read.stream().mapToInt(Integer::intValue).toArray();
            this.styles = null;

            if (this.in.startsWith("\\[", position)) {
                this.text.append('[');
                position += 2;
            } else if (this.in.startsWith("[", position)) {
                var close = this.in.indexOf(']', position);
                if (close > 0 && STYLE_GROUP.matcher(this.in.substring(position + 1, close)).matches()) {
                    var codes = this.in.substring(position + 1, close);
                    this.styles = codes.isEmpty() ? null : TextUtils.getStyleArray(codes);
                    position = close + 1;
                }
            }

            this.index = position;
            return true;
        }

        /**
         * Adds the text that was read since the last code to the root, with the current colors and styles.
         */
        private void flush() {
            if (this.text.isEmpty()) {
                return;
            }

            var part = this.text.toString();
            this.text.setLength(0);

            if (this.colors == null) {
                this.root.append(Component.literal(part));
                return;
            }

            if (this.colors.length == 1) {
                this.root.append(this.styled(part, this.colors[0]));
                return;
            }

            var points = part.codePoints().toArray();
            for (var i = 0; i < points.length; i++) {
                this.root.append(this.styled(new String(points, i, 1), TextUtils.gradientColor(this.colors, i, points.length)));
            }
        }

        /**
         * Creates a part with a color and the current styles.
         *
         * @param part the text of the part
         * @param color the RGB value of the color
         * @return the styled part
         */
        private MutableComponent styled(String part, int color) {
            var component = Component.literal(part).withColor(color);
            if (this.styles != null) {
                TextUtils.applyStyleArray(component, this.styles);
            }
            return component;
        }
    }

    /**
     * @param components components to append as-is, or other objects to append as their {@link String#valueOf(Object)}
     * @return a new component with every argument appended in order
     */
    public static MutableComponent combine(Object... components) {
        var combined = Component.literal("");
        for (var object : components) {
            if (object instanceof Component component) {
                combined.append(component);
            } else {
                combined.append(String.valueOf(object));
            }
        }
        return combined;
    }

    /**
     * Gives the English ordinal suffix of a number: {@code st}, {@code nd}, {@code rd} or {@code th}. Numbers that end
     * in 11, 12 or 13 take {@code th}. Use it as a lang key to translate the suffix.
     *
     * @param number the number
     * @return the suffix
     */
    public static String ordinalSuffix(long number) {
        var lastTwo = Math.abs(number % 100);
        if (lastTwo >= 11 && lastTwo <= 13) {
            return "th";
        }

        return switch ((int) (lastTwo % 10)) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
    }

    /**
     * Writes a number as an English ordinal, for example {@code 1st}, {@code 2nd}, {@code 11th} or {@code 23rd}.
     *
     * @param number the number
     * @return the number and its suffix
     */
    public static String ordinal(long number) {
        return number + TextUtils.ordinalSuffix(number);
    }

    /**
     * Writes a count with the singular or plural form of a noun, for example {@code 1 player} or {@code 3 players}.
     *
     * @param count the count
     * @param singular the noun for a count of one
     * @param plural the noun for any other count
     * @return the count, a space and the noun
     */
    public static String count(long count, String singular, String plural) {
        return count + " " + (count == 1 ? singular : plural);
    }

    /**
     * Removes line breaks, but keeps escaped {@code \n} sequences.
     */
    public static String stripNewlines(String in) {
        return in.replace("\\n", "\\NEWLINE").replace("\n", "").replace("\\NEWLINE", "\\n");
    }

    /**
     * @return the strings joined with spaces
     */
    public static String concat(String... strings) {
        return TextUtils.concat(0, " ", strings);
    }

    /**
     * @param start the index of the first string to include
     * @param delimiter the separator between strings
     * @param strings the strings to join
     * @return the strings from {@code start} onwards, joined with the delimiter
     */
    public static String concat(int start, String delimiter, String... strings) {
        return TextUtils.concat(start, strings.length, delimiter, strings);
    }

    /**
     * @param start the index of the first string to include
     * @param end the index after the last string to include
     * @param delimiter the separator between strings
     * @param strings the strings to join
     * @return the strings from {@code start} to {@code end}, joined with the delimiter
     */
    public static String concat(int start, int end, String delimiter, String... strings) {
        var builder = new StringBuilder();
        for (var i = start; i < strings.length; i++) {
            if (i >= end) {
                break;
            }

            if (!builder.isEmpty()) {
                builder.append(delimiter);
            }

            builder.append(strings[i]);
        }
        return builder.toString();
    }

    /**
     * Joins all strings, but replaces the string at {@code exceptIndex} with {@code exceptString}.
     *
     * @param exceptIndex the index of the string to replace
     * @param exceptString the string to put in its place
     * @param delimiter the separator between strings
     * @param strings the strings to join
     * @return the joined string
     */
    public static String concatExcept(int exceptIndex, String exceptString, String delimiter, String... strings) {
        var builder = new StringBuilder();
        for (var i = 0; i < strings.length; i++) {
            if (!builder.isEmpty()) {
                builder.append(delimiter);
            }

            if (i == exceptIndex) {
                builder.append(exceptString);
            } else {
                builder.append(strings[i]);
            }
        }
        return builder.toString();
    }

    /**
     * Removes every character that is not ASCII. ASCII punctuation stays.
     */
    public static String stripSpecialCharacters(String in) {
        return CharMatcher.ascii().retainFrom(in);
    }

    /**
     * Reads vanilla style codes into an array of obfuscated, bold, strikethrough, underlined and italic flags.
     *
     * @param codes any of {@code k}, {@code l}, {@code m}, {@code n} and {@code o}, in either case. {@code r} turns
     *     every style off.
     * @return the style array, or {@link #NO_STYLE}
     */
    public static boolean[] getStyleArray(String codes) {
        var chars = new HashSet<Character>();
        for (var c : codes.toCharArray()) {
            chars.add(c);
        }

        if (chars.contains('R') || chars.contains('r')) {
            return TextUtils.NO_STYLE;
        }

        return new boolean[]{
                chars.contains('K') || chars.contains('k'),
                chars.contains('L') || chars.contains('l'),
                chars.contains('M') || chars.contains('m'),
                chars.contains('N') || chars.contains('n'),
                chars.contains('O') || chars.contains('o')
        };
    }

    /**
     * Applies a style array to the component and all of its siblings.
     * This turns off any style that the array does not set.
     *
     * @param text the component to style
     * @param style an array from {@link #getStyleArray(String)}
     */
    public static void applyStyleArray(MutableComponent text, boolean[] style) {
        for (var sibling : text.getSiblings()) {
            if (sibling instanceof MutableComponent component) {
                TextUtils.applyStyleArray(component, style);
            }
        }

        text.setStyle(text.getStyle().withObfuscated(style[0]).withBold(style[1]).withStrikethrough(style[2]).withUnderlined(style[3]).withItalic(style[4]));
    }

    /**
     * @return a component holding a single space, not an empty one
     */
    public static MutableComponent empty() {
        return Component.literal(" ");
    }

    /**
     * Converts the object to {@link Text} as {@link #asText(Object)} does. Then replaces the placeholders for each
     * context in order. If no placeholder provider is installed, the placeholders do not change.
     *
     * @param textLike the text to convert
     * @param contexts the objects to resolve placeholders against, such as a player
     * @return the text with the placeholders replaced
     */
    public static Text asTextWithPlaceholders(Object textLike, Object... contexts) {
        var text = TextUtils.asText(textLike);
        for (var context : contexts) {
            text = AtlantisPlaceholderProxy.replace(context, text);
        }
        return text;
    }

    /**
     * Converts the object to {@link Text} as {@link #asText(Object)} does. Then replaces the placeholders for each
     * context in order. If no placeholder provider is installed, the placeholders do not change.
     *
     * @param textLike the text to convert
     * @param contexts the objects to resolve placeholders against, such as a player
     * @return the text with the placeholders replaced
     */
    public static Text asTextWithPlaceholders(Object textLike, Collection<Object> contexts) {
        var text = TextUtils.asText(textLike);
        for (var context : contexts) {
            text = AtlantisPlaceholderProxy.replace(context, text);
        }
        return text;
    }

    /**
     * @param textLike a {@link Text}, which is returned as-is, a component, which loses its styling, an Adventure
     *     component, which keeps its styling as MiniMessage, null, which gives empty text, or any other object, which
     *     is converted with toString
     * @return the object as {@link Text}
     */
    public static Text asText(Object textLike) {
        return switch (textLike) {
            case MutableComponent mutableComponent -> Text.of(mutableComponent);
            case Text text -> text;
            case ComponentLike component -> Text.of(component.asComponent());
            case null -> Text.of("");
            default -> Text.of(textLike.toString());
        };
    }

    /**
     * {@link #asTextWithPlaceholders(Object, Object...)}, compiled to a component.
     */
    public static MutableComponent asComponentWithPlaceholders(Object textLike, Object... contexts) {
        return TextUtils.asTextWithPlaceholders(textLike, contexts).compile();
    }

    /**
     * {@link #asTextWithPlaceholders(Object, Collection)}, compiled to a component.
     */
    public static MutableComponent asComponentWithPlaceholders(Object textLike, Collection<Object> contexts) {
        return TextUtils.asTextWithPlaceholders(textLike, contexts).compile();
    }

    /**
     * @param textLike a component, which is returned as-is, a {@link Text}, which is compiled, an Adventure component,
     *     which is converted, or any other object, which is converted with toString and colorized. Must not be null.
     * @return the object as a component
     */
    public static MutableComponent asComponent(Object textLike) {
        if (textLike instanceof MutableComponent component) {
            return component;
        } else if (textLike instanceof Text text) {
            return text.compile();
        } else if (textLike instanceof ComponentLike component) {
            return Adventure.toNative(component);
        } else {
            return Text.of(textLike.toString()).compile();
        }
    }

    /**
     * @param textLike a component, a {@link Text}, an Adventure component, or any other object. Must not be null.
     * @return the component's plain text, the {@link Text}'s uncompiled string with its color codes, the Adventure
     *     component's plain text, or the object's toString
     */
    public static String asString(Object textLike) {
        if (textLike instanceof MutableComponent component) {
            return component.getString();
        } else if (textLike instanceof Text text) {
            return text.get();
        } else if (textLike instanceof ComponentLike component) {
            return Adventure.plain(component);
        } else {
            return textLike.toString();
        }
    }

    /**
     * Turns text into plain text, without its color codes and formatting tags.
     *
     * @param textLike the text, as any value that {@link #asText(Object)} accepts
     * @return the plain text
     */
    public static String plain(Object textLike) {
        return ChatFormatting.stripFormatting(TextUtils.asText(textLike).compile(false).getString());
    }

    /**
     * Converts each element with {@link #asText(Object)}.
     * This method reuses {@link Text} elements, so they can be immutable.
     */
    public static Text[] toArray(Object[] textLikes) {
        var texts = new Text[textLikes.length];
        for (var i = 0; i < textLikes.length; i++) {
            texts[i] = TextUtils.asText(textLikes[i]);
        }
        return texts;
    }

    /**
     * Converts each element with {@link #asText(Object)} into a new, mutable {@link Text}.
     */
    public static Text[] toMutableArray(Object[] textLikes) {
        var texts = new Text[textLikes.length];
        for (var i = 0; i < textLikes.length; i++) {
            texts[i] = TextUtils.asText(textLikes[i]).mutable();
        }
        return texts;
    }

    /**
     * Joins two arrays into a new array.
     *
     * @param a1 the strings to put first
     * @param a2 the strings to put after them
     * @return a new array with the strings of {@code a1}, then the strings of {@code a2}
     */
    public static String[] join(String[] a1, String... a2) {
        var join = new String[a1.length + a2.length];
        System.arraycopy(a1, 0, join, 0, a1.length);
        System.arraycopy(a2, 0, join, a1.length, a2.length);

        return join;
    }

    /**
     * Counts how many times a character occurs in the string.
     *
     * @param string the string to search
     * @param test the character to count
     * @return the number of occurrences
     */
    public static int countCharOccurrence(String string, char test) {
        var count = 0;
        for (var c : string.toCharArray()) {
            if (c == test) {
                count++;
            }
        }
        return count;
    }

    /**
     * Use this to check that brackets are balanced.
     *
     * @return the number of {@code add} characters minus the number of {@code subtract} characters
     */
    public static int countCharOccurrenceDifference(String string, char add, char subtract) {
        var count = 0;
        for (var c : string.toCharArray()) {
            if (c == add) {
                count++;
            } else if (c == subtract) {
                count--;
            }
        }
        return count;
    }

    /**
     * Adds a word that {@link #capitalizeEachWord(String)} leaves in lower case. This applies to every mod.
     *
     * @param word the word, in lower case
     */
    public static void setNonCapitalizedWord(String word) {
        TextUtils.DO_NOT_CAPITALIZE.add(word);
    }

    /**
     * @see #capitalizeEachWord(String, Set)
     */
    public static Text capitalizeEachWord(Text in) {
        return TextUtils.capitalizeEachWord(in, TextUtils.DO_NOT_CAPITALIZE);
    }

    /**
     * @see #capitalizeEachWord(String, Set)
     */
    public static Text capitalizeEachWord(Text in, Set<String> doNotCapitalize) {
        return Text.of(TextUtils.capitalizeEachWord(in.get(), doNotCapitalize));
    }

    /**
     * Converts the string to title case. After the first word, short words such as "the" and "of" stay in lower case.
     *
     * @see #capitalizeEachWord(String, Set)
     */
    public static String capitalizeEachWord(String in) {
        return TextUtils.capitalizeEachWord(in, TextUtils.DO_NOT_CAPITALIZE);
    }

    /**
     * Converts the string to lower case, then capitalizes each word separated by a space.
     * The first word is always capitalized.
     *
     * @param in the string to capitalize
     * @param doNotCapitalize lower case words to leave as they are after the first word
     * @return the capitalized string
     */
    public static String capitalizeEachWord(String in, Set<String> doNotCapitalize) {
        var builder = new StringBuilder();
        var split = in.toLowerCase(Locale.ROOT).split(" ");
        var first = true;
        for (var word : split) {
            if (!builder.isEmpty()) {
                builder.append(" ");
            }

            var capitalize = first || !doNotCapitalize.contains(word);
            builder.append(capitalize ? StringUtils.capitalize(word) : word);
            first = false;
        }
        return builder.toString();
    }

    /**
     * Sets the click event on the component and its direct siblings, but not on their own siblings.
     *
     * @return the same component
     */
    public static MutableComponent applyClickEvent(MutableComponent text, ClickEvent event) {
        text.setStyle(text.getStyle().withClickEvent(event));

        for (var component : text.getSiblings()) {
            if (component instanceof MutableComponent sibling) {
                sibling.setStyle(sibling.getStyle().withClickEvent(event));
            }
        }

        return text;
    }

    /**
     * Sets the hover event on the component and its direct siblings, but not on their own siblings.
     *
     * @return the same component
     */
    public static MutableComponent applyHoverEvent(MutableComponent text, HoverEvent event) {
        text.setStyle(text.getStyle().withHoverEvent(event));

        for (var component : text.getSiblings()) {
            if (component instanceof MutableComponent sibling) {
                sibling.setStyle(sibling.getStyle().withHoverEvent(event));
            }
        }

        return text;
    }

    /**
     * @return whether {@link Double#parseDouble(String)} accepts the string, which includes signs, decimals, exponents
     *     and "NaN"
     */
    public static boolean isNumberParsable(String string) {
        try {
            Double.parseDouble(string);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * @return whether every character is a digit from 0 to 9. True for an empty string.
     */
    public static boolean isNumber(String string) {
        for (var ch : string.toCharArray()) {
            if (!TextUtils.isNumeral(ch)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param ch the character to check
     * @return whether the character is a digit from 0 to 9
     */
    public static boolean isNumeral(char ch) {
        return ch >= '0' && ch <= '9';
    }
}
