package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link TextUtils#format} puts values into a text: the raw text that it gives, and the text that a player
 * sees after the compile. Each case has the inputs and the results of the numbered arguments before 9.4.0, with names
 * in place of the numbers.
 */
@MinecraftBootstrapped
class TextFormatTest {

    private static final Placeholder PLAYER = Placeholder.of("player");
    private static final Placeholder GYM = Placeholder.of("gym");
    private static final Placeholder LEADER = Placeholder.of("leader");
    private static final Placeholder COUNT = Placeholder.of("count");
    private static final Placeholder PRICE = Placeholder.of("price");
    private static final Placeholder REWARDS = Placeholder.of("rewards");
    private static final Placeholder WHEN = Placeholder.of("when");

    /**
     * Checks that a {@link Text} value goes in as its raw value, so its color codes and tags apply, to the value only:
     * the value goes in between value tags, with its legacy code read as a tag.
     */
    @Test
    void aTextValueKeepsItsCodesAndTags() {
        var formatted = TextUtils.format(Tags.GRAY + "Hello %player%" + Tags.GRAY + "!", PLAYER.with(Text.of("&bSteve")));

        assertThat(formatted.get()).isEqualTo("<gray>Hello <atlantis_value><atlantis_legacy:b>Steve</atlantis_value><gray>!");
        assertThat(TextUtils.plain(formatted)).isEqualTo("Hello Steve!");
        assertThat(ShownText.of(formatted.compile())).isEqualTo("gray\"Hello \" aqua\"Steve\" gray\"!\"");
    }

    /**
     * Checks that a component value goes in as its plain text, without its style.
     */
    @Test
    void aComponentValueLosesItsStyle() {
        var formatted = TextUtils.format("Gym %gym%", GYM.with(Component.literal("Rock").withStyle(ChatFormatting.RED)));

        assertThat(formatted.get()).isEqualTo("Gym Rock");
        assertThat(formatted.compile().getString()).isEqualTo("Gym Rock");
    }

    /**
     * Checks that a {@code null} value goes in as {@code null}.
     */
    @Test
    void aNullValueIsTheWordNull() {
        assertThat(TextUtils.format("Leader: %leader%", LEADER.with(null)).get()).isEqualTo("Leader: null");
    }

    /**
     * Checks that numbers go in as {@link String#valueOf(Object)} gives them.
     */
    @Test
    void numbersGoInAsTheyAre() {
        assertThat(TextUtils.format("%count% for $%price%", COUNT.with(3), PRICE.with(2.5)).get()).isEqualTo("3 for $2.5");
    }

    /**
     * Checks that an escaped value shows as it is, with its tags, codes and back slashes as text.
     */
    @Test
    void anEscapedValueShowsAsItIs() {
        var name = "<red>&cEvil\\";
        var formatted = TextUtils.format(Tags.GRAY + "Hi %player%", PLAYER.with(TextUtils.escape(name)));

        assertThat(formatted.get()).isEqualTo("<gray>Hi " + TextUtils.escape(name));
        assertThat(TextUtils.plain(formatted)).isEqualTo("Hi " + name);
    }

    /**
     * Checks that a value is not escaped: a tag in it styles the value, and only the value.
     */
    @Test
    void aTagInAValueStylesOnlyTheValue() {
        var formatted = TextUtils.format("%player% wins", PLAYER.with(Tags.RED + "Steve"));
        var shown = formatted.compile();

        assertThat(formatted.get()).isEqualTo("<atlantis_value><red>Steve</atlantis_value> wins");
        assertThat(shown.getString()).isEqualTo("Steve wins");
        assertThat(shown.toFlatList().getFirst().getStyle().getColor()).isEqualTo(TextColor.fromLegacyFormat(ChatFormatting.RED));
        assertThat(ShownText.of(shown)).isEqualTo("red\"Steve\" none\" wins\"");
    }

    /**
     * Checks that a placeholder in a value is not filled: the value goes in once, as it is.
     */
    @Test
    void aPlaceholderInAValueStays() {
        assertThat(TextUtils.format("%player%: %gym%", PLAYER.with("Bob"), GYM.with("%player%")).get()).isEqualTo("Bob: %player%");
    }

    /**
     * Checks that a formatted lang text can be the value of another, as its raw value.
     */
    @Test
    void aFormattedTextCanBeAValue() {
        var rewards = TextUtils.format("&7%count% items", COUNT.with(3));
        var formatted = TextUtils.format("%gym%: %rewards%", GYM.with("Rock Gym"), REWARDS.with(rewards));

        assertThat(formatted.get()).isEqualTo("Rock Gym: <atlantis_value><atlantis_legacy:7>3 items</atlantis_value>");
        assertThat(TextUtils.plain(formatted)).isEqualTo("Rock Gym: 3 items");
        assertThat(ShownText.of(formatted.compile())).isEqualTo("none\"Rock Gym: \" gray\"3 items\"");
    }

    /**
     * Checks that a text without values stays as it is, and that the result is a new mutable text without the flags of
     * the text.
     */
    @Test
    void theResultIsANewPlainText() {
        var miniMessage = Text.of("<click:run_command:/spawn>Go</click> %when%").miniMessage();
        var formatted = TextUtils.format(miniMessage, WHEN.with("now"));

        assertThat(TextUtils.format("no values %when%").get()).isEqualTo("no values %when%");
        assertThat((Object) formatted).isNotSameAs(miniMessage).isNotInstanceOf(Text.Immutable.class);
        assertThat(formatted.compile().getString()).isEqualTo("<click:run_command:/spawn>Go</click> now");
    }
}
