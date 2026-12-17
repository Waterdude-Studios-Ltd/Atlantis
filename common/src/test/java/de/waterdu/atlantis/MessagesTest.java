package de.waterdu.atlantis;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.self.AtlantisCommand;
import de.waterdu.atlantis.testing.TineTesting;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.ShownText;
import de.waterdu.atlantis.util.text.TextUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the lang file of Atlantis, {@link Messages}: its placeholders, its defaults before the file is read, and that
 * a changed text changes what Atlantis shows.
 */
class MessagesTest {

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        TineTesting.bootstrap();
    }

    /**
     * Gives the configs back and removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        TineTesting.clearConfigs();
        Mods.resetForTesting();
    }

    /**
     * Checks that no text has a numbered or a one-letter placeholder.
     */
    @Test
    void noTextHasAnOldPlaceholder() {
        assertThat(TineTesting.oldPlaceholders(Messages.class)).isEmpty();
    }

    /**
     * Checks that the defaults of Atlantis' lang and settings are written with tags, without a legacy code.
     */
    @Test
    void noDefaultHasALegacyCode() {
        assertThat(TineTesting.legacyCodes(Messages.class)).isEmpty();
        assertThat(TineTesting.legacyCodes(Settings.class)).isEmpty();
    }

    /**
     * Checks that each placeholder of a text is declared in {@link Placeholders}.
     *
     * @throws IllegalAccessException if a constant cannot be read
     */
    @Test
    void eachPlaceholderIsDeclaredOnce() throws IllegalAccessException {
        var declared = new HashSet<String>();
        for (var field : Placeholders.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == Placeholder.class) {
                assertThat(declared.add(((Placeholder) field.get(null)).name())).isTrue();
            }
        }

        var used = new HashSet<String>();
        TineTesting.placeholders(Messages.class).values().forEach(used::addAll);

        assertThat(declared).containsAll(used);
        assertThat(used).containsAll(declared);
        assertThat(TineTesting.placeholders(Messages.class)).containsEntry("helpLineWithDescription", Set.of("command", "usage", "description"));
    }

    /**
     * Checks that Atlantis shows the defaults with no set-up, as in the unit test of a Tine, and also when other
     * configs of Atlantis are registered but not the lang file.
     */
    @Test
    void theDefaultsApplyBeforeTheFileIsRead() {
        assertThat(Atlantis.messages().promptCancelled).isEqualTo("<gray>Cancelled.");
        assertThat(Atlantis.messages()).isSameAs(Atlantis.messages());

        TineTesting.configs(Settings.class);

        assertThat(Atlantis.messages().goBack).isEqualTo("<blue>Go Back");
    }

    /**
     * Checks that the texts come from the lang file when it is registered, and that a changed text changes the
     * prefix, the error and the messages about Water.
     */
    @Test
    void aChangedTextChangesWhatIsShown() {
        TineTesting.configs(Messages.class);
        var messages = TineTesting.put(new Messages());
        messages.prefix = "<gold>[A] ";
        messages.error = "<red>Fehler!";
        TineTesting.put(messages);

        assertThat(Atlantis.messages()).isSameAs(messages);
        assertThat(ShownText.of(AtlantisCommand.prefixed(TextUtils.asComponent(Atlantis.messages().error)))).isEqualTo("gold\"[A] \" red\"Fehler!\"");
        assertThat(Atlantis.CONFIG.format(Messages.class, "error").get()).isEqualTo("<red>Fehler!");
    }
}
