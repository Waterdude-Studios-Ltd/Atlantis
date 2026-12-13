package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.network.chat.Style;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins that a value filled into a text keeps its look to itself, for each mix of tags and legacy codes in the text and
 * in the value: the look of the value ends where the value ends, and a value without a look of its own takes the look
 * of the text around it. Each look is what a client shows, part by part ({@link ShownText}).
 */
@MinecraftBootstrapped
class FilledTextTest {

    private static final Placeholder VALUE = Placeholder.of("value");
    private static final Placeholder NAME = Placeholder.of("name");

    /**
     * Checks the look of a text filled with one value.
     *
     * @param text the text
     * @param value the value
     * @param shown the look that a client shows
     */
    @ParameterizedTest(name = "{0} with {1}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            <gray>Leader %value%<gray>!     | &bMisty          | gray"Leader " aqua"Misty" gray"!"
            <gray>Leader %value%!           | &bMisty          | gray"Leader " aqua"Misty" gray"!"
            <gray>Leader %value%!           | Mis&oty          | gray"Leader Mis" gray+italic"ty" gray"!"
            <gray>Leader %value%!           | &lBob            | gray"Leader " gray+bold"Bob" gray"!"
            &7Leader %value%!               | <aqua>Misty      | gray"Leader " aqua"Misty" gray"!"
            <gray>Leader %value%!           | <aqua>Misty      | gray"Leader " aqua"Misty" gray"!"
            &7Leader %value%!               | &bMisty          | gray"Leader " aqua"Misty" gray"!"
            &7Leader %value%&7!             | &bMisty          | gray"Leader " aqua"Misty" gray"!"
            <gray>Leader %value%!           | Misty            | gray"Leader Misty!"
            &7Leader %value%!               | Misty            | gray"Leader Misty!"
            &7&lLeader %value% now          | &bMisty          | gray+bold"Leader " aqua"Misty" gray+bold" now"
            <gray><bold>Leader %value% now  | <aqua>Misty      | gray+bold"Leader " aqua+bold"Misty" gray+bold" now"
            <gray>A %value%!                | <aqua>x<reset>y  | gray"A " aqua"x" gray"y!"
            <gray>A %value%!                | &#ff0000Red      | gray"A " #ff0000"Red" gray"!"
            &#ff0000Red %value% end         | &bX              | #ff0000"Red " aqua"X" #ff0000" end"
            <gray>A %value%!                | &&bMisty         | gray"A &bMisty!"
            <red>%value%<red> and %value%   | &bA              | aqua"A" red" and " aqua"A"
            <gray>A %value%!                | §bX              | gray"A " aqua"X" gray"!"
            <gray>A %value%!                | &#ff0000[l]X     | gray"A " #ff0000+bold"X" gray"!"
            &7A %value% &rB                 | &bX              | gray"A " aqua"X" gray" " none"B"
            &7A %value%!                    | <bold>X          | gray"A " gray+bold"X" gray"!"
            """)
    void aValueKeepsItsLookToItself(String text, String value, String shown) {
        var filled = TextUtils.format(text, VALUE.with(value)).compile();

        assertThat(ShownText.of(filled)).isEqualTo(shown);
    }

    /**
     * Checks that a value with a legacy color code in a lore line turns italic off only for itself, as a client does
     * for a legacy code.
     */
    @Test
    void aLegacyValueInLoreEndsItsOwnItalic() {
        var filled = TextUtils.format("<gray>A %value%!", VALUE.with("&bX")).compile();

        assertThat(ShownText.of(filled, Style.EMPTY.withItalic(true))).isEqualTo("gray+italic\"A \" aqua\"X\" gray+italic\"!\"");
    }

    /**
     * Checks that a {@link Text} value keeps its look to itself.
     */
    @Test
    void aTextValueKeepsItsLookToItself() {
        var filled = TextUtils.format("<gray>Leader %value%!", VALUE.with(Text.of("<aqua>Misty"))).compile();

        assertThat(ShownText.of(filled)).isEqualTo("gray\"Leader \" aqua\"Misty\" gray\"!\"");
    }

    /**
     * Checks that a filled text as the value of another fill keeps its look to itself, with the value inside it.
     */
    @Test
    void aNestedFillKeepsEachLook() {
        var inner = TextUtils.format("<gold>[%name%]", NAME.with("&bX"));
        var filled = TextUtils.format("<gray>A %value%!", VALUE.with(inner)).compile();

        assertThat(ShownText.of(filled)).isEqualTo("gray\"A \" gold\"[\" aqua\"X\" gold\"]\" gray\"!\"");
    }

    /**
     * Checks that a value inside a gradient of the text takes the gradient, as before.
     */
    @Test
    void aValueInAGradientTakesTheGradient() {
        var plain = TextUtils.format("<gradient:#55ffff:#00aaaa>%value%</gradient>", VALUE.with("Atlantis")).compile();
        var styled = TextUtils.format("<gradient:#55ffff:#00aaaa>%value%</gradient>", VALUE.with("<bold>Atlantis")).compile();

        assertThat(ShownText.of(styled).replace("+bold", "")).isEqualTo(ShownText.of(plain));
    }

    /**
     * Checks that a value with no look of its own fills the text as it is, so the text is the same as before.
     */
    @Test
    void aPlainValueFillsTheTextAsItIs() {
        assertThat(TextUtils.format("&7Leader %value%!", VALUE.with("Misty")).get()).isEqualTo("&7Leader Misty!");
        assertThat(TextUtils.format("<gray>Leader %value%!", VALUE.with(TextUtils.escape("<red>&b"))).get()).isEqualTo("<gray>Leader \\<red>&&b!");
    }

    /**
     * Checks that the tags around a value cannot be written by a player: an escaped value stays text.
     */
    @Test
    void aPlayerCannotEndTheValue() {
        var filled = TextUtils.format("<gray>A %value%!", VALUE.with(TextUtils.escape("</atlantis_value><red>x"))).compile();

        assertThat(ShownText.of(filled)).isEqualTo("gray\"A </atlantis_value><red>x!\"");
    }
}
