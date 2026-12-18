package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.lang.AtlantisLangTesting;
import de.waterdu.atlantis.lang.LangRegistry;
import de.waterdu.atlantis.util.text.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link TineTesting#text(de.waterdu.atlantis.lang.LangEntry, String)}: a test changes one lang text, and
 * {@link TineTesting#clearConfigs()} gives the registry back as it was.
 */
class TineTestingTextTest {

    private static final String NOT_A_PLAYER = "Only players can use this command!";
    private static final String FAILED = "The command failed. See the log!";

    /**
     * Gives the lang texts back and removes the texts of Atlantis that a test loaded.
     */
    @AfterEach
    void reset() {
        TineTesting.clearConfigs();
        LangRegistry.remove(Atlantis.ID);
    }

    /**
     * Checks that a changed text replaces its default until {@code clearConfigs()}, and that the other entries keep
     * their defaults.
     */
    @Test
    void aTextReplacesItsDefaultUntilClearConfigs() {
        TineTesting.text(Strings.Command.NotAPlayer, "Only humans!");

        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo("Only humans!");
        assertThat(Strings.Command.Failed.format().get()).isEqualTo(FAILED);
        assertThat(Strings.Command.NotAPlayer.warning().get()).endsWith("Only humans!").isNotEqualTo("Only humans!");

        TineTesting.clearConfigs();

        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo(NOT_A_PLAYER);
        assertThat(LangRegistry.isLoaded(Atlantis.ID)).isFalse();
    }

    /**
     * Checks that {@code clearConfigs()} gives a loaded owner back its texts, and does not remove it.
     */
    @Test
    void aLoadedOwnerGetsItsTextsBack() {
        AtlantisLangTesting.load();
        TineTesting.text(Strings.Command.NotAPlayer, "Only humans!");
        TineTesting.text(Strings.Command.Failed, "Broken!");

        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo("Only humans!");
        assertThat(Strings.Command.Failed.format().get()).isEqualTo("Broken!");

        TineTesting.clearConfigs();

        assertThat(LangRegistry.isLoaded(Atlantis.ID)).isTrue();
        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo(NOT_A_PLAYER);
        assertThat(Strings.Command.Failed.format().get()).isEqualTo(FAILED);
    }

    /**
     * Checks that a change of the message after the call does not change the text.
     */
    @Test
    void theMessageIsCopied() {
        var message = Message.of("Only humans!");
        TineTesting.text(Strings.Command.NotAPlayer, message);
        message.update(Text.of("Changed later!"));

        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo("Only humans!");
    }
}
