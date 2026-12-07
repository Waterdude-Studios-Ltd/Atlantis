package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Works with colors that are stored as MiniMessage color tags, such as {@code <light_purple>}. It knows the 16 named
 * colors, their names and the wool that shows each one, for example in a color picker.
 */
public final class Colors {

    private static final List<NamedColor> NAMED = List.of(
            new NamedColor("black", Blocks.BLACK_WOOL),
            new NamedColor("dark_blue", Blocks.BLUE_WOOL),
            new NamedColor("dark_green", Blocks.GREEN_WOOL),
            new NamedColor("dark_aqua", Blocks.CYAN_WOOL),
            new NamedColor("dark_red", Blocks.RED_WOOL),
            new NamedColor("dark_purple", Blocks.PURPLE_WOOL),
            new NamedColor("gold", Blocks.ORANGE_WOOL),
            new NamedColor("gray", Blocks.LIGHT_GRAY_WOOL),
            new NamedColor("dark_gray", Blocks.GRAY_WOOL),
            new NamedColor("blue", Blocks.BLUE_WOOL),
            new NamedColor("green", Blocks.LIME_WOOL),
            new NamedColor("aqua", Blocks.LIGHT_BLUE_WOOL),
            new NamedColor("red", Blocks.RED_WOOL),
            new NamedColor("light_purple", Blocks.MAGENTA_WOOL),
            new NamedColor("yellow", Blocks.YELLOW_WOOL),
            new NamedColor("white", Blocks.WHITE_WOOL)
    );

    /**
     * Prevents instantiation.
     */
    private Colors() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the tags of the named colors.
     *
     * @return the tags of the 16 named colors, in the order of the legacy color codes {@code 0} to {@code f}
     */
    public static List<String> named() {
        return NAMED.stream().map(NamedColor::tag).toList();
    }

    /**
     * Gets the name of a color to show to players.
     *
     * @param tag a color tag
     * @return the name of a named color, such as {@code Light Purple}, or the tag of any other color
     */
    public static String friendlyName(String tag) {
        var color = Colors.find(tag);
        if (color == null) {
            return tag;
        }

        return Arrays.stream(color.name().split("_")).map(StringUtils::capitalize).collect(Collectors.joining(" "));
    }

    /**
     * Gets the named color after a color, for example to cycle through the colors.
     *
     * @param tag a color tag
     * @return the tag of the next named color. After white it is black, and for any other color it is the first one.
     */
    public static String next(String tag) {
        var color = Colors.find(tag);
        var index = color == null ? -1 : NAMED.indexOf(color);
        return NAMED.get((index + 1) % NAMED.size()).tag();
    }

    /**
     * Gets the wool that shows a color.
     *
     * @param tag a color tag
     * @return the wool of a named color, or white wool for any other color
     */
    public static Block wool(String tag) {
        var color = Colors.find(tag);
        return color == null ? Blocks.WHITE_WOOL : color.wool();
    }

    /**
     * Finds the named color of a tag.
     *
     * @param tag a color tag, in any case
     * @return the named color of the tag, or {@code null} if the tag is not one
     */
    private static @Nullable NamedColor find(@Nullable String tag) {
        if (tag == null) {
            return null;
        }

        var lower = tag.toLowerCase(Locale.ROOT);
        for (var color : NAMED) {
            if (color.tag().equals(lower)) {
                return color;
            }
        }

        return null;
    }

    /**
     * A named color.
     *
     * @param name the name in MiniMessage, such as {@code light_purple}
     * @param wool the wool that shows the color
     */
    private record NamedColor(String name, Block wool) {

        /**
         * Gets the MiniMessage tag of the color.
         *
         * @return the MiniMessage tag of the color
         */
        private String tag() {
            return "<" + this.name + ">";
        }
    }
}
