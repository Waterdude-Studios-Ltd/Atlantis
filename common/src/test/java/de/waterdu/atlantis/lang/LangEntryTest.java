package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.ShownText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link LangEntry} gets its texts from {@link LangRegistry} or from its defaults.
 */
@MinecraftBootstrapped
class LangEntryTest {

    private static final String MOD = "testmod";
    private static final Placeholder NAME = Placeholder.of("name");
    private static final Placeholder COUNT = Placeholder.of("count");
    private static final LangPrefixes PREFIXES = new LangPrefixes(Message.of("[i] "), Message.of("[s] "), Message.of("[w] "));

    /**
     * Removes the texts that a test put in the registry.
     */
    @AfterEach
    void clearRegistry() {
        LangRegistry.clearForTesting();
    }

    /**
     * Checks that an entry gives its default text before the registry has texts of its mod.
     */
    @Test
    void givesTheDefaultBeforeTheRegistryLoads() {
        var entry = LangEntry.of(MOD, "gym.doesnt_exist", Message.of("%name% does not exist!"), PREFIXES);

        assertThat(entry.format(NAME.with("Fire")).get()).isEqualTo("Fire does not exist!");
    }

    /**
     * Checks that an entry gives the text of the registry when the registry has one.
     */
    @Test
    void givesTheRegistryText() {
        var entry = LangEntry.of(MOD, "gym.doesnt_exist", Message.of("default"), PREFIXES);
        LangRegistry.putForTesting(MOD, Map.of("gym.doesnt_exist", Message.of("x")));

        assertThat(entry.format().get()).isEqualTo("x");
    }

    /**
     * Checks that the prefixed methods put the prefix in front of the message, and do not fill the prefix with the
     * values.
     */
    @Test
    void prefixedMethodsPutThePrefixInFront() {
        var entry = LangEntry.of(MOD, "done", Message.of("%name% done."), PREFIXES);
        LangRegistry.putForTesting(MOD, Map.of(
                LangFile.PREFIX, Message.of("<%name%> "),
                LangFile.SUCCESS, Message.of("(%name%) "),
                LangFile.WARNING, Message.of("{%name%} ")
        ));

        assertThat(entry.prefixed(NAME.with("A")).get()).isEqualTo("<%name%> A done.");
        assertThat(entry.success(NAME.with("A")).get()).isEqualTo("(%name%) A done.");
        assertThat(entry.warning(NAME.with("A")).get()).isEqualTo("{%name%} A done.");
    }

    /**
     * Checks that a prefix that the registry does not have falls back to its default.
     */
    @Test
    void prefixFallsBackToItsDefault() {
        var entry = LangEntry.of(MOD, "done", Message.of("default"), PREFIXES);
        LangRegistry.putForTesting(MOD, Map.of("done", Message.of("Done.")));

        assertThat(entry.prefixed().get()).isEqualTo("[i] Done.");
        assertThat(entry.success().get()).isEqualTo("[s] Done.");
        assertThat(entry.warning().get()).isEqualTo("[w] Done.");
    }

    /**
     * Checks that {@code article()} and {@code plural(...)} chain, and that each form keeps the flags of the form it
     * came from.
     */
    @Test
    void articleAndPluralChain() {
        var day = LangEntry.of(MOD, "time.day", Message.of("%count% day").withPlural("s").withArticle("a "), PREFIXES);

        assertThat(day.plural(2).format(COUNT.with(2)).get()).isEqualTo("2 days");
        assertThat(day.plural(1).format(COUNT.with(1)).get()).isEqualTo("1 day");
        assertThat(day.plural(true).format(COUNT.with(3)).get()).isEqualTo("3 days");
        assertThat(day.article().format(COUNT.with(1)).get()).isEqualTo("a 1 day");
        assertThat(day.article().plural(5).format(COUNT.with(5)).get()).isEqualTo("a 5 days");
        assertThat(day.plural(5).article().plural(1).format(COUNT.with(1)).get()).isEqualTo("a 1 day");
        assertThat(day.plural(2).success(COUNT.with(2)).get()).isEqualTo("[s] 2 days");
    }

    /**
     * Checks that {@link LangRegistry#remove(String)} drops the texts of the owner and gives their count.
     */
    @Test
    void removeDropsTheOwner() {
        var entry = LangEntry.of(MOD, "a", Message.of("default"), PREFIXES);
        LangRegistry.putForTesting(MOD, Map.of("a", Message.of("x"), "b", Message.of("y")));

        assertThat(LangRegistry.countOwnedBy(MOD)).isEqualTo(2);
        assertThat(LangRegistry.remove(MOD)).isEqualTo(2);
        assertThat(entry.format().get()).isEqualTo("default");
        assertThat(LangRegistry.countOwnedBy(MOD)).isZero();
        assertThat(LangRegistry.remove(MOD)).isZero();
    }

    /**
     * Checks that the placeholders come from the text, the article and the plural of the default, in the order that
     * they first occur, and not from the text of the registry.
     */
    @Test
    void placeholdersComeFromTheDefault() {
        var entry = LangEntry.of(MOD, "a", Message.of("%name% has %count%").withArticle("%size% ").withPlural("%name%s"), PREFIXES);
        LangRegistry.putForTesting(MOD, Map.of("a", Message.of("%other%")));

        assertThat(entry.placeholders()).containsExactly("name", "count", "size");
        assertThat(entry.mod()).isEqualTo(MOD);
        assertThat(entry.path()).isEqualTo("a");
        assertThat(entry).hasToString("testmod:a");
    }

    /**
     * Checks that an owner's text with a {@code §} code compiles after a prefix with tags.
     */
    @Test
    void sectionCodesCompileAfterAPrefixWithTags() {
        var prefix = Message.of("<black>[<gradient:red:gold>Test</gradient>]<gray> ");
        var entry = LangEntry.of(MOD, "failed", Message.of("§cFailed"), new LangPrefixes(prefix, prefix, prefix));

        for (var text : List.of(entry.prefixed(), entry.success(), entry.warning())) {
            assertThat(ShownText.of(text.compile())).endsWith("red\"Failed\"");
        }
    }
}
