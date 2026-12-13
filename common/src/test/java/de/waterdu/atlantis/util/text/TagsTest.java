package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link Tags} against the compiler of {@link TextUtils#compile(String)}.
 */
@MinecraftBootstrapped
class TagsTest {

    private static final Map<String, ChatFormatting> COLORS = new LinkedHashMap<>();
    private static final Map<String, Predicate<Style>> DECORATIONS = new LinkedHashMap<>();

    static {
        COLORS.put(Tags.BLACK, ChatFormatting.BLACK);
        COLORS.put(Tags.DARK_BLUE, ChatFormatting.DARK_BLUE);
        COLORS.put(Tags.DARK_GREEN, ChatFormatting.DARK_GREEN);
        COLORS.put(Tags.DARK_AQUA, ChatFormatting.DARK_AQUA);
        COLORS.put(Tags.DARK_RED, ChatFormatting.DARK_RED);
        COLORS.put(Tags.DARK_PURPLE, ChatFormatting.DARK_PURPLE);
        COLORS.put(Tags.GOLD, ChatFormatting.GOLD);
        COLORS.put(Tags.GRAY, ChatFormatting.GRAY);
        COLORS.put(Tags.DARK_GRAY, ChatFormatting.DARK_GRAY);
        COLORS.put(Tags.BLUE, ChatFormatting.BLUE);
        COLORS.put(Tags.GREEN, ChatFormatting.GREEN);
        COLORS.put(Tags.AQUA, ChatFormatting.AQUA);
        COLORS.put(Tags.RED, ChatFormatting.RED);
        COLORS.put(Tags.LIGHT_PURPLE, ChatFormatting.LIGHT_PURPLE);
        COLORS.put(Tags.YELLOW, ChatFormatting.YELLOW);
        COLORS.put(Tags.WHITE, ChatFormatting.WHITE);

        DECORATIONS.put(Tags.BOLD, Style::isBold);
        DECORATIONS.put(Tags.ITALIC, Style::isItalic);
        DECORATIONS.put(Tags.UNDERLINED, Style::isUnderlined);
        DECORATIONS.put(Tags.STRIKETHROUGH, Style::isStrikethrough);
        DECORATIONS.put(Tags.OBFUSCATED, Style::isObfuscated);
    }

    /**
     * Flattens a component into its parts with text, each with the style that it shows: its own style over the styles
     * of its parents.
     *
     * @param component the component to flatten
     * @param parent the style of the parent
     * @param parts the list to add the parts to
     * @return the list of parts
     */
    private static List<Component> parts(Component component, Style parent, List<Component> parts) {
        var style = component.getStyle().applyTo(parent);
        var own = component.plainCopy().withStyle(style);
        if (!own.getString().isEmpty()) {
            parts.add(own);
        }

        for (var sibling : component.getSiblings()) {
            TagsTest.parts(sibling, style, parts);
        }

        return parts;
    }

    /**
     * Compiles a text and gets the style that one part of it shows.
     *
     * @param text the text to compile
     * @param part the text of the part
     * @return the style of the part
     */
    private static Style styleOf(String text, String part) {
        return TagsTest.parts(TextUtils.compile(text), Style.EMPTY, new ArrayList<>()).stream()
                .filter(component -> component.getString().equals(part))
                .findFirst()
                .orElseThrow()
                .getStyle();
    }

    /**
     * Checks that each color constant compiles to the color of its name, and only to that color.
     */
    @Test
    void eachColorCompilesToItsColor() {
        COLORS.forEach((tag, color) -> {
            var style = TagsTest.styleOf(tag + "x", "x");

            assertThat(style.getColor()).as(tag).isEqualTo(TextColor.fromLegacyFormat(color));
            assertThat(style.isBold() || style.isItalic() || style.isUnderlined() || style.isStrikethrough() || style.isObfuscated()).as(tag).isFalse();
        });
    }

    /**
     * Checks that each decoration constant turns on its decoration, and only that one.
     */
    @Test
    void eachDecorationCompilesToItsDecoration() {
        DECORATIONS.forEach((tag, decoration) -> {
            var style = TagsTest.styleOf(tag + "x", "x");

            assertThat(decoration.test(style)).as(tag).isTrue();
            assertThat(style.getColor()).as(tag).isNull();
            DECORATIONS.forEach((other, test) -> {
                if (!other.equals(tag)) {
                    assertThat(test.test(style)).as(tag + " sets " + other).isFalse();
                }
            });
        });
    }

    /**
     * Checks that {@link Tags#RESET} removes the color and the styles of the tags before it.
     */
    @Test
    void resetRemovesEarlierColorsAndStyles() {
        var text = Tags.RED + Tags.BOLD + "a" + Tags.RESET + "b";

        assertThat(TagsTest.styleOf(text, "a").isBold()).isTrue();
        assertThat(TagsTest.styleOf(text, "b").getColor()).isNull();
        assertThat(TagsTest.styleOf(text, "b").isBold()).isFalse();
    }

    /**
     * Checks that each constant is a tag of the compiler, so that it does not show as text, and that the test covers
     * every constant of the class.
     */
    @Test
    void everyConstantIsATagAndIsTested() throws IllegalAccessException {
        var constants = new ArrayList<String>();
        for (var field : Tags.class.getDeclaredFields()) {
            if (Modifier.isPublic(field.getModifiers()) && Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                constants.add((String) field.get(null));
            }
        }

        var tested = new ArrayList<String>(COLORS.keySet());
        tested.addAll(DECORATIONS.keySet());
        tested.add(Tags.RESET);
        assertThat(constants).containsExactlyInAnyOrderElementsOf(tested);
        for (var constant : constants) {
            assertThat(TextUtils.compile(constant + "x").getString()).as(constant).isEqualTo("x");
        }
    }

    /**
     * Checks that the constants are compile-time constants, which a {@code case} label accepts.
     */
    @Test
    void constantsAreCompileTimeConstants() {
        var label = switch (Tags.GRAY + "x") {
            case Tags.WHITE + "x" -> "white";
            case Tags.GRAY + "x" -> "gray";
            default -> "other";
        };

        assertThat(label).isEqualTo("gray");
    }

    /**
     * Checks that {@link Colors#named()} lists the color constants, in the order of the legacy color codes.
     */
    @Test
    void namedColorsAreTheColorConstants() {
        assertThat(Colors.named()).containsExactlyElementsOf(COLORS.keySet());
        assertThat(Arrays.stream(ChatFormatting.values()).filter(ChatFormatting::isColor).map(color -> "<" + color.getName() + ">").toList())
                .containsExactlyElementsOf(COLORS.keySet());
    }

    /**
     * Checks that a closing tag ends the color of its tag, and keeps the tags before it.
     */
    @Test
    void closeEndsTheTag() {
        var text = Tags.BOLD + Tags.DARK_GRAY + "a" + Tags.close(Tags.DARK_GRAY) + "b";

        assertThat(Tags.close(Tags.DARK_GRAY)).isEqualTo("</dark_gray>");
        assertThat(Tags.close("<gradient:red:blue>")).isEqualTo("</gradient>");
        assertThat(TagsTest.styleOf(text, "a").getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.DARK_GRAY));
        assertThat(TagsTest.styleOf(text, "b").getColor()).isNull();
        assertThat(TagsTest.styleOf(text, "b").isBold()).isTrue();
    }

    /**
     * Checks that a text that is not one opening tag is refused.
     */
    @Test
    void closeRefusesOtherText() {
        for (var text : List.of("", "<>", "gray", "</gray>", "<gray>x", "<gray><bold>")) {
            assertThatThrownBy(() -> Tags.close(text)).as(text).isInstanceOf(IllegalArgumentException.class);
        }
    }

    /**
     * Checks that a hex tag has six lower case digits, ignores the alpha bits, and compiles to its color.
     */
    @Test
    void hexCompilesToItsColor() {
        assertThat(Tags.hex(0xFF5555)).isEqualTo("<#ff5555>");
        assertThat(Tags.hex(0x0000FF)).isEqualTo("<#0000ff>");
        assertThat(Tags.hex(0xAA123456)).isEqualTo("<#123456>");
        assertThat(TagsTest.styleOf(Tags.hex(0x123456) + "x", "x").getColor()).isEqualTo(TextColor.fromRgb(0x123456));
    }
}
