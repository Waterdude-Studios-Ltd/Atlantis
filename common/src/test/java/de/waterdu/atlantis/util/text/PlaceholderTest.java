package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.Config;
import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.ui.api.Layout;
import de.waterdu.atlantis.util.server.Command;
import de.waterdu.atlantis.util.server.ServerUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link Placeholder} and the named fill of {@link TextUtils#format(String, Placeholder.Value...)}.
 */
class PlaceholderTest {

    private static final Placeholder PLAYER = Placeholder.of("player");
    private static final Placeholder VENUE = Placeholder.of("venue");
    private static final Placeholder LEADER_TITLE = Placeholder.of("leader_title");

    /**
     * Checks that a placeholder shows as its name between two marks.
     */
    @Test
    void aPlaceholderShowsAsItIsWritten() {
        assertThat(PLAYER).hasToString("%player%");
        assertThat(LEADER_TITLE.name()).isEqualTo("leader_title");
        assertThat(Placeholder.of("player")).isEqualTo(PLAYER);
    }

    /**
     * Checks that a name must be lower case letters, digits and {@code _}, and start with a letter.
     *
     * @param name a name that is not valid
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "Player", "1", "2nd", "_player", "leader title", "player%", "p-name"})
    void aNameThatIsNotValidFails(String name) {
        assertThatThrownBy(() -> Placeholder.of(name)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * Checks that every value of a call fills its placeholder, also when it occurs twice.
     */
    @Test
    void eachValueFillsItsPlaceholders() {
        var formatted = TextUtils.format("%player% of %venue%, %player%!", PLAYER.with("Steve"), VENUE.with("Rock Gym"));

        assertThat(formatted.get()).isEqualTo("Steve of Rock Gym, Steve!");
    }

    /**
     * Checks that a placeholder without a value, a name that is not valid and a numbered placeholder stay as they are.
     */
    @Test
    void placeholdersWithoutAValueStay() {
        var formatted = TextUtils.format("%player% %1 %p %Player% %aquagyms_badgecount% %venue%", PLAYER.with("Steve"));

        assertThat(formatted.get()).isEqualTo("Steve %1 %p %Player% %aquagyms_badgecount% %venue%");
    }

    /**
     * Checks that a value whose name the text does not have changes nothing.
     */
    @Test
    void aValueForANameThatIsNotInTheTextChangesNothing() {
        assertThat(TextUtils.format("Hello %player%", PLAYER.with("Steve"), VENUE.with("Rock")).get()).isEqualTo("Hello Steve");
        assertThat(TextUtils.format("Hello", VENUE.with("Rock")).get()).isEqualTo("Hello");
    }

    /**
     * Checks that placeholders are read from left to right, so a {@code %} next to a placeholder is text.
     */
    @Test
    void placeholdersAreReadFromLeftToRight() {
        assertThat(TextUtils.format("%player%%venue%", PLAYER.with("a"), VENUE.with("b")).get()).isEqualTo("ab");
        assertThat(TextUtils.format("%player%s team", PLAYER.with("Steve")).get()).isEqualTo("Steves team");
        assertThat(TextUtils.format("100% of %player%", PLAYER.with("Steve")).get()).isEqualTo("100% of Steve");
        assertThat(TextUtils.format("%venue%player%", PLAYER.with("Steve")).get()).isEqualTo("%venue%player%");
    }

    /**
     * Checks that the last value counts when two values have the same name.
     */
    @Test
    void theLastValueOfANameCounts() {
        assertThat(TextUtils.format("%player%", PLAYER.with("a"), PLAYER.with("b")).get()).isEqualTo("b");
    }

    /**
     * Checks that a value with {@code $} or {@code \} goes in as it is.
     */
    @Test
    void replacementCharactersInAValueStay() {
        assertThat(TextUtils.format("%player%", PLAYER.with("$1 \\ $0")).get()).isEqualTo("$1 \\ $0");
    }

    /**
     * Checks that {@link Text#format} and the {@link Text} form of {@link TextUtils#format} fill the same way.
     */
    @Test
    void textFormatsTheSame() {
        var text = Text.of("%player% has %venue%");

        assertThat(text.format(PLAYER.with("Steve"), VENUE.with(3)).get()).isEqualTo("Steve has 3");
        assertThat(TextUtils.format(text, PLAYER.with("Steve"), VENUE.with(3)).get()).isEqualTo("Steve has 3");
        assertThat(text.format().get()).isEqualTo("%player% has %venue%");
    }

    /**
     * Checks that {@link Placeholder#names(String)} lists each name once, in the order of the text.
     */
    @Test
    void namesListsThePlaceholdersOfAText() {
        assertThat(Placeholder.names("%venue% %player% %venue% %1 %p %Player% 100%")).containsExactly("venue", "player");
        assertThat(Placeholder.names("no placeholders")).isEmpty();
    }

    /**
     * Checks that no entry point that fills a text takes numbered arguments as {@code Object...}, so a call that
     * passes a plain value does not compile, and that each takes {@link Placeholder.Value} values.
     *
     * @param type the class of the entry points
     */
    @ParameterizedTest
    @ValueSource(classes = {TextUtils.class, Text.class, Message.class, Config.class, AtlantisConfigProxy.Impl.class, Layout.class, ServerUtils.class, Command.Executable.class, Command.CommandContext.class})
    void noEntryPointTakesNumberedArguments(Class<?> type) {
        var names = Set.of("format", "formatPositive", "formatNeutral", "formatNegative", "get", "title", "buttonAt", "makeSimplePage", "openSimplePage", "performCommand", "execute", "executeUnsafe", "placeholders");
        var methods = Arrays.stream(type.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && names.contains(method.getName()))
                .toList();

        assertThat(methods).isNotEmpty();
        assertThat(methods).noneMatch(method -> Arrays.asList(method.getParameterTypes()).contains(Object[].class));
    }

    /**
     * Checks the fill that {@code Command} uses: it replaces only the names it has, in one pass.
     */
    @Test
    void fillReplacesOnlyItsNames() {
        assertThat(Placeholder.fill("give %player% %item%", Map.of("player", "%item%"))).isEqualTo("give %item% %item%");
        assertThat(Placeholder.fill("give %player%", Map.of())).isEqualTo("give %player%");
    }
}
