package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.world.item.DyeColor;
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
 * colors, their names, and the wool, dye and glass pane that show each one, for example in a color picker. The tags
 * are the constants of {@link Tags}.
 */
public final class Colors {

    private static final List<NamedColor> NAMED = List.of(
            new NamedColor(Tags.BLACK, Blocks.BLACK_WOOL, DyeColor.BLACK),
            new NamedColor(Tags.DARK_BLUE, Blocks.BLUE_WOOL, DyeColor.BLUE),
            new NamedColor(Tags.DARK_GREEN, Blocks.GREEN_WOOL, DyeColor.GREEN),
            new NamedColor(Tags.DARK_AQUA, Blocks.CYAN_WOOL, DyeColor.CYAN),
            new NamedColor(Tags.DARK_RED, Blocks.RED_WOOL, DyeColor.RED),
            new NamedColor(Tags.DARK_PURPLE, Blocks.PURPLE_WOOL, DyeColor.PURPLE),
            new NamedColor(Tags.GOLD, Blocks.ORANGE_WOOL, DyeColor.ORANGE),
            new NamedColor(Tags.GRAY, Blocks.LIGHT_GRAY_WOOL, DyeColor.LIGHT_GRAY),
            new NamedColor(Tags.DARK_GRAY, Blocks.GRAY_WOOL, DyeColor.GRAY),
            new NamedColor(Tags.BLUE, Blocks.BLUE_WOOL, DyeColor.BLUE),
            new NamedColor(Tags.GREEN, Blocks.LIME_WOOL, DyeColor.LIME),
            new NamedColor(Tags.AQUA, Blocks.LIGHT_BLUE_WOOL, DyeColor.LIGHT_BLUE),
            new NamedColor(Tags.RED, Blocks.RED_WOOL, DyeColor.RED),
            new NamedColor(Tags.LIGHT_PURPLE, Blocks.MAGENTA_WOOL, DyeColor.MAGENTA),
            new NamedColor(Tags.YELLOW, Blocks.YELLOW_WOOL, DyeColor.YELLOW),
            new NamedColor(Tags.WHITE, Blocks.WHITE_WOOL, DyeColor.WHITE)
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
     * Gets the name of a dye color to show to players.
     *
     * @param color the dye color
     * @return the name, such as {@code Light Blue}
     */
    public static String friendlyName(DyeColor color) {
        return Arrays.stream(color.getName().split("_")).map(StringUtils::capitalize).collect(Collectors.joining(" "));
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
     * Gets the dye color that is nearest to a named color. Two pairs of named colors share a dye: {@code dark_blue}
     * and {@code blue} are blue, and {@code dark_red} and {@code red} are red.
     *
     * @param tag a color tag
     * @return the dye color, or {@code null} if the tag is not a named color
     */
    public static @Nullable DyeColor dye(String tag) {
        var color = Colors.find(tag);
        return color == null ? null : color.dye();
    }

    /**
     * Gets the stained glass pane that shows a color.
     *
     * @param tag a color tag
     * @return the pane of the dye of a named color, or a white pane for any other color
     */
    public static Block pane(String tag) {
        var dye = Colors.dye(tag);
        return dye == null ? Blocks.WHITE_STAINED_GLASS_PANE : Colors.pane(dye);
    }

    /**
     * Gets the stained glass pane of a dye color.
     *
     * @param color the dye color
     * @return the pane
     */
    public static Block pane(DyeColor color) {
        return switch (color) {
            case WHITE -> Blocks.WHITE_STAINED_GLASS_PANE;
            case ORANGE -> Blocks.ORANGE_STAINED_GLASS_PANE;
            case MAGENTA -> Blocks.MAGENTA_STAINED_GLASS_PANE;
            case LIGHT_BLUE -> Blocks.LIGHT_BLUE_STAINED_GLASS_PANE;
            case YELLOW -> Blocks.YELLOW_STAINED_GLASS_PANE;
            case LIME -> Blocks.LIME_STAINED_GLASS_PANE;
            case PINK -> Blocks.PINK_STAINED_GLASS_PANE;
            case GRAY -> Blocks.GRAY_STAINED_GLASS_PANE;
            case LIGHT_GRAY -> Blocks.LIGHT_GRAY_STAINED_GLASS_PANE;
            case CYAN -> Blocks.CYAN_STAINED_GLASS_PANE;
            case PURPLE -> Blocks.PURPLE_STAINED_GLASS_PANE;
            case BLUE -> Blocks.BLUE_STAINED_GLASS_PANE;
            case BROWN -> Blocks.BROWN_STAINED_GLASS_PANE;
            case GREEN -> Blocks.GREEN_STAINED_GLASS_PANE;
            case RED -> Blocks.RED_STAINED_GLASS_PANE;
            case BLACK -> Blocks.BLACK_STAINED_GLASS_PANE;
        };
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
     * @param tag the tag of the color, a constant of {@link Tags}
     * @param wool the wool that shows the color
     * @param dye the dye color that is nearest to the color
     */
    private record NamedColor(String tag, Block wool, DyeColor dye) {

        /**
         * Gets the name of the color in MiniMessage.
         *
         * @return the name, such as {@code light_purple}
         */
        private String name() {
            return this.tag.substring(1, this.tag.length() - 1);
        }
    }
}
