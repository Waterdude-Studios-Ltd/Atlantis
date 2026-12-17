package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.testing.TineTestingConfigsTest.ShopMessages;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the placeholder checks of {@link TineTesting} on the i18n classes of a Tine.
 */
class TineTestingPlaceholdersTest {

    /**
     * Checks that the placeholders of each text are listed by field, in the order of the text.
     */
    @Test
    void placeholdersAreListedForEachText() {
        var placeholders = TineTesting.placeholders(ShopMessages.class);

        assertThat(placeholders).containsOnlyKeys("title", "item", "coins", "back");
        assertThat(placeholders.get("item")).containsExactly("item", "price");
        assertThat(placeholders.get("coins")).containsExactly("coins");
        assertThat(placeholders.get("back")).isEmpty();
    }

    /**
     * Checks that a lang class with named placeholders only has no old placeholders.
     */
    @Test
    void namedPlaceholdersAreNotOld() {
        assertThat(TineTesting.oldPlaceholders(ShopMessages.class)).isEmpty();
    }

    /**
     * Checks that numbered and single-letter placeholders are found, also in the article of a message, and that a
     * one-letter name between two marks, a static field and text after a placeholder are not.
     */
    @Test
    void oldPlaceholdersAreFound() {
        var old = TineTesting.oldPlaceholders(OldMessages.class);

        assertThat(old).containsOnlyKeys("viewTeamTitle", "fighting", "item");
        assertThat(old.get("viewTeamTitle")).containsExactly("%1", "%2");
        assertThat(old.get("fighting")).containsExactly("%p", "%l", "%10");
        assertThat(old.get("item")).containsExactly("%1");
        assertThat(TineTesting.placeholders(OldMessages.class).get("position")).isEqualTo(Set.of("x", "y", "player"));
    }

    /**
     * Checks that a class without a public constructor without parameters is refused.
     */
    @Test
    void aClassWithoutAConstructorIsRefused() {
        assertThatThrownBy(() -> TineTesting.oldPlaceholders(NoConstructor.class)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("constructor");
    }

    /**
     * An i18n class with placeholders of the old style.
     */
    public static final class OldMessages implements Configuration {

        public static final String HELP = "%1 is a static field";

        public String viewTeamTitle = "%1's %2 Team";
        public String fighting = "%p is fighting %l at 100%! %10";
        public Message item = Message.of("%item%").withArticle("%1 ");
        public String position = "%x% %y% %player%s";
        public String done = "Done.";
        private final List<String> notAText = List.of("%1");
    }

    /**
     * Checks that legacy codes are found in the order of each text, also hex codes, {@code §} codes and codes in the
     * article of a message, and that {@code &&}, tags and a static field are not codes.
     */
    @Test
    void legacyCodesAreFound() {
        var codes = TineTesting.legacyCodes(LegacyMessages.class);

        assertThat(codes).containsOnlyKeys("noSpaces", "header", "item");
        assertThat(codes.get("noSpaces")).containsExactly("&c");
        assertThat(codes.get("header")).containsExactly("&#FF0000", "§l", "&r");
        assertThat(codes.get("item")).containsExactly("&7");
        assertThat(TineTesting.legacyCodes(ShopMessages.class)).isEmpty();
    }

    /**
     * An i18n class with legacy codes in its defaults.
     */
    public static final class LegacyMessages implements Configuration {

        public static final String HELP = "&cstatic";

        public String noSpaces = "&cNo spaces!";
        public String header = "&#FF0000Big §lTitle&r";
        public Message item = Message.of("<red>%item%").withArticle("&7a ");
        public String escaped = "Fish && Chips &&c";
        public String tags = "<red>Fine <bold>text";
    }

    /**
     * An i18n class without a public constructor without parameters.
     */
    public static final class NoConstructor implements Configuration {

        public String text = "%1";

        /**
         * Creates the class.
         *
         * @param text the text
         */
        public NoConstructor(String text) {
            this.text = text;
        }
    }
}
