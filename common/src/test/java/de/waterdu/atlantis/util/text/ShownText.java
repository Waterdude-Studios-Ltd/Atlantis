package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.StringDecomposer;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Describes what a client shows for a component, part by part, so that a test can pin the look of a text. It reads
 * the component as the client does: the style of each part, merged with the styles of its parents, and the legacy
 * codes such as {@code §7} in its literal text. Parts with the same color and decorations are joined.
 */
public final class ShownText {

    private ShownText() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Describes a chat message.
     *
     * @param component the component
     * @return each part as {@code color+decorations"text"}, joined with spaces, such as {@code gray"Name: " white"Rock"}
     */
    public static String of(Component component) {
        return ShownText.of(component, Style.EMPTY);
    }

    /**
     * Describes a component that the client shows on top of a style, such as the lore style of an item.
     *
     * @param component the component
     * @param base the style that the client puts below the component
     * @return each part as {@code color+decorations"text"}, joined with spaces
     */
    public static String of(Component component, Style base) {
        var runs = new ArrayList<Run>();
        component.visit((style, text) -> {
            StringDecomposer.iterateFormatted(text, style, (index, shown, codePoint) -> {
                ShownText.add(runs, shown, Character.toString(codePoint));
                return true;
            });
            return Optional.<FormattedText>empty();
        }, base);

        var parts = new ArrayList<String>();
        for (var run : runs) {
            parts.add(run.describe());
        }

        return String.join(" ", parts);
    }

    /**
     * Adds a character to the last run if it has the same look, or starts a new run.
     *
     * @param runs the runs so far
     * @param style the style of the character
     * @param text the character
     */
    private static void add(List<Run> runs, Style style, String text) {
        var look = ShownText.look(style);
        if (!runs.isEmpty() && runs.getLast().look.equals(look)) {
            runs.getLast().text.append(text);
            return;
        }

        runs.add(new Run(look, new StringBuilder(text)));
    }

    /**
     * @param style the style of a character
     * @return the color and the decorations that the client shows, such as {@code red+bold}
     */
    private static String look(Style style) {
        var color = style.getColor();
        var look = new StringBuilder(color == null ? "none" : ShownText.color(color));
        if (style.isBold()) {
            look.append("+bold");
        }

        if (style.isItalic()) {
            look.append("+italic");
        }

        if (style.isUnderlined()) {
            look.append("+underlined");
        }

        if (style.isStrikethrough()) {
            look.append("+strikethrough");
        }

        if (style.isObfuscated()) {
            look.append("+obfuscated");
        }

        return look.toString();
    }

    /**
     * Names a color by its RGB value, so that a named color and a hex color with the same value look the same.
     *
     * @param color a color
     * @return the name of the legacy color with the same value, such as {@code aqua}, or the hex value, such as
     *     {@code #3079ff}
     */
    private static String color(TextColor color) {
        for (var formatting : ChatFormatting.values()) {
            if (formatting.isColor() && Integer.valueOf(color.getValue()).equals(formatting.getColor())) {
                return formatting.getName();
            }
        }

        return String.format("#%06x", color.getValue());
    }

    /**
     * One part with one look.
     *
     * @param look the color and the decorations
     * @param text the text of the part
     */
    private record Run(String look, StringBuilder text) {

        /**
         * @return the part as {@code look"text"}
         */
        private String describe() {
            return this.look + "\"" + this.text + "\"";
        }
    }
}
