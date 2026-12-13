package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link TextUtils#format} puts values into a text: the raw text that it gives, and the text that a player
 * sees after the compile.
 */
@MinecraftBootstrapped
class TextFormatTest {

    /**
     * Checks that a {@link Text} value goes in as its raw value, so its color codes and tags apply.
     */
    @Test
    void aTextValueKeepsItsCodesAndTags() {
        var formatted = TextUtils.format(Tags.GRAY + "Hello %1" + Tags.GRAY + "!", Text.of("&bSteve"));

        assertThat(formatted.get()).isEqualTo("<gray>Hello &bSteve<gray>!");
        assertThat(TextUtils.plain(formatted)).isEqualTo("Hello Steve!");
    }

    /**
     * Checks that a component value goes in as its plain text, without its style.
     */
    @Test
    void aComponentValueLosesItsStyle() {
        var formatted = TextUtils.format("Gym %1", Component.literal("Rock").withStyle(ChatFormatting.RED));

        assertThat(formatted.get()).isEqualTo("Gym Rock");
        assertThat(formatted.compile().getString()).isEqualTo("Gym Rock");
    }

    /**
     * Checks that a {@code null} value goes in as {@code null}.
     */
    @Test
    void aNullValueIsTheWordNull() {
        assertThat(TextUtils.format("Leader: %1", (Object) null).get()).isEqualTo("Leader: null");
    }

    /**
     * Checks that numbers go in as {@link String#valueOf(Object)} gives them.
     */
    @Test
    void numbersGoInAsTheyAre() {
        assertThat(TextUtils.format("%1 for $%2", 3, 2.5).get()).isEqualTo("3 for $2.5");
    }

    /**
     * Checks that an escaped value shows as it is, with its tags, codes and back slashes as text.
     */
    @Test
    void anEscapedValueShowsAsItIs() {
        var name = "<red>&cEvil\\";
        var formatted = TextUtils.format(Tags.GRAY + "Hi %1", TextUtils.escape(name));

        assertThat(formatted.get()).isEqualTo("<gray>Hi " + TextUtils.escape(name));
        assertThat(TextUtils.plain(formatted)).isEqualTo("Hi " + name);
    }

    /**
     * Checks that a value is not escaped: a tag in it styles the text after it.
     */
    @Test
    void aTagInAValueStylesTheText() {
        var formatted = TextUtils.format("%1 wins", Tags.RED + "Steve");
        var shown = formatted.compile();

        assertThat(formatted.get()).isEqualTo("<red>Steve wins");
        assertThat(shown.getString()).isEqualTo("Steve wins");
        assertThat(shown.toFlatList().getFirst().getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.RED));
    }

    /**
     * Checks that a placeholder in a value is not filled: the value goes in once, as it is.
     */
    @Test
    void aPlaceholderInAValueStays() {
        assertThat(TextUtils.format("%1: %2", "Bob", "%1").get()).isEqualTo("Bob: %1");
    }

    /**
     * Checks that a formatted lang text can be the value of another, as its raw value.
     */
    @Test
    void aFormattedTextCanBeAValue() {
        var rewards = TextUtils.format("&7%1 items", 3);
        var formatted = TextUtils.format("%1: %2", "Rock Gym", rewards);

        assertThat(formatted.get()).isEqualTo("Rock Gym: &73 items");
        assertThat(TextUtils.plain(formatted)).isEqualTo("Rock Gym: 3 items");
    }

    /**
     * Checks that a text without values stays as it is, and that the result is a new mutable text without the flags of
     * the text.
     */
    @Test
    void theResultIsANewPlainText() {
        var miniMessage = Text.of("<click:run_command:/spawn>Go</click> %1").miniMessage();
        var formatted = TextUtils.format(miniMessage, "now");

        assertThat(TextUtils.format("no values %1").get()).isEqualTo("no values %1");
        assertThat((Object) formatted).isNotSameAs(miniMessage).isNotInstanceOf(Text.Immutable.class);
        assertThat(formatted.compile().getString()).isEqualTo("<click:run_command:/spawn>Go</click> now");
    }
}
