package de.waterdu.atlantis.testing;

import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.lang.Message;
import de.waterdu.atlantis.testing.AddonTestingConfigsTest.ShopMenu;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the legacy code check of {@link AddonTesting} on the config classes of an addon.
 */
class AddonTestingLegacyCodesTest {

    /**
     * Checks that legacy codes are found in the order of each text, also hex codes, {@code §} codes and codes in the
     * article of a message, and that {@code &&}, tags and a static field are not codes.
     */
    @Test
    void legacyCodesAreFound() {
        var codes = AddonTesting.legacyCodes(LegacyMessages.class);

        assertThat(codes).containsOnlyKeys("noSpaces", "header", "item");
        assertThat(codes.get("noSpaces")).containsExactly("&c");
        assertThat(codes.get("header")).containsExactly("&#FF0000", "§l", "&r");
        assertThat(codes.get("item")).containsExactly("&7");
        assertThat(AddonTesting.legacyCodes(ShopMenu.class)).isEmpty();
    }

    /**
     * Checks that a class without a public constructor without parameters is refused.
     */
    @Test
    void aClassWithoutAConstructorIsRefused() {
        assertThatThrownBy(() -> AddonTesting.legacyCodes(NoConstructor.class)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("constructor");
    }

    /**
     * A config class with legacy codes in its defaults.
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
     * A config class without a public constructor without parameters.
     */
    public static final class NoConstructor implements Configuration {

        public String text = "&c";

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
