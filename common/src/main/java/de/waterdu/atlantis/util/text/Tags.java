package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * Holds the MiniMessage formatting tags that {@link TextUtils#compile(String)} reads, as constants. Use them for text
 * that code builds, so that a typing error in a tag fails to compile and does not show as text in the game:
 * <pre>{@code
 * builder.name(Tags.YELLOW + "Copy to Gym").loreLine(Tags.GRAY + "Every gym data of this " + Tags.WHITE + "gym");
 * MessageUtils.send(Tags.GRAY + "Type the name, or " + Tags.WHITE + "cancel" + Tags.GRAY + ":", source);
 * }</pre>
 * Each constant is the opening tag, as a compile-time constant, so a constant plus a literal is also a constant that
 * a {@code static final} field, a {@code case} label or an annotation can use. Default text in a lang or config file
 * keeps its tags as text, because owners read it in the file.
 *
 * @see Colors
 */
public final class Tags {

    /**
     * The color {@code black}, legacy code {@code 0}.
     */
    public static final String BLACK = "<black>";
    /**
     * The color {@code dark_blue}, legacy code {@code 1}.
     */
    public static final String DARK_BLUE = "<dark_blue>";
    /**
     * The color {@code dark_green}, legacy code {@code 2}.
     */
    public static final String DARK_GREEN = "<dark_green>";
    /**
     * The color {@code dark_aqua}, legacy code {@code 3}.
     */
    public static final String DARK_AQUA = "<dark_aqua>";
    /**
     * The color {@code dark_red}, legacy code {@code 4}.
     */
    public static final String DARK_RED = "<dark_red>";
    /**
     * The color {@code dark_purple}, legacy code {@code 5}.
     */
    public static final String DARK_PURPLE = "<dark_purple>";
    /**
     * The color {@code gold}, legacy code {@code 6}.
     */
    public static final String GOLD = "<gold>";
    /**
     * The color {@code gray}, legacy code {@code 7}.
     */
    public static final String GRAY = "<gray>";
    /**
     * The color {@code dark_gray}, legacy code {@code 8}.
     */
    public static final String DARK_GRAY = "<dark_gray>";
    /**
     * The color {@code blue}, legacy code {@code 9}.
     */
    public static final String BLUE = "<blue>";
    /**
     * The color {@code green}, legacy code {@code a}.
     */
    public static final String GREEN = "<green>";
    /**
     * The color {@code aqua}, legacy code {@code b}.
     */
    public static final String AQUA = "<aqua>";
    /**
     * The color {@code red}, legacy code {@code c}.
     */
    public static final String RED = "<red>";
    /**
     * The color {@code light_purple}, legacy code {@code d}.
     */
    public static final String LIGHT_PURPLE = "<light_purple>";
    /**
     * The color {@code yellow}, legacy code {@code e}.
     */
    public static final String YELLOW = "<yellow>";
    /**
     * The color {@code white}, legacy code {@code f}.
     */
    public static final String WHITE = "<white>";
    /**
     * Bold text, legacy code {@code l}.
     */
    public static final String BOLD = "<bold>";
    /**
     * Italic text, legacy code {@code o}.
     */
    public static final String ITALIC = "<italic>";
    /**
     * Underlined text, legacy code {@code n}.
     */
    public static final String UNDERLINED = "<underlined>";
    /**
     * Text with a line through it, legacy code {@code m}.
     */
    public static final String STRIKETHROUGH = "<strikethrough>";
    /**
     * Text that changes all the time, legacy code {@code k}.
     */
    public static final String OBFUSCATED = "<obfuscated>";
    /**
     * Removes every color and style that tags before it set, legacy code {@code r}.
     */
    public static final String RESET = "<reset>";

    private Tags() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the closing tag of a tag. Text after the closing tag no longer has the color or style of the tag, but keeps
     * the styles of the tags before it. For a tag with arguments, the closing tag has only the name.
     * <pre>{@code
     * Tags.DARK_GRAY + "Gyms > " + Tags.close(Tags.DARK_GRAY) + title
     * }</pre>
     *
     * @param tag an opening tag, such as {@link #DARK_GRAY} or {@code <gradient:red:blue>}
     * @return the closing tag, such as {@code </dark_gray>} or {@code </gradient>}
     * @throws IllegalArgumentException if the text is not one opening tag
     */
    public static String close(String tag) {
        if (tag.length() < 3 || tag.charAt(0) != '<' || tag.charAt(1) == '/' || tag.indexOf('>') != tag.length() - 1) {
            throw new IllegalArgumentException("Not an opening tag: " + tag);
        }

        var end = tag.indexOf(':');
        return "</" + tag.substring(1, end < 0 ? tag.length() - 1 : end) + ">";
    }

    /**
     * Gets the tag of a color as an RGB value.
     *
     * @param rgb the color, such as {@code 0xFF5555}. The bits above the 24 bits of the color are ignored.
     * @return the tag, such as {@code <#ff5555>}
     */
    public static String hex(int rgb) {
        return String.format("<#%06x>", rgb & 0xFFFFFF);
    }
}
