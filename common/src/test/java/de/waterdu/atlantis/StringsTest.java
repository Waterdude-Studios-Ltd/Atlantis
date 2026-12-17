package de.waterdu.atlantis;

import de.waterdu.atlantis.lang.LangFile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Objects;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the lang file of Atlantis, {@code META-INF/atlantis/lang.toml}, and the class {@link Strings} that the build
 * makes from it.
 */
class StringsTest {

    private static final Pattern OLD_PLACEHOLDER = Pattern.compile("%[a-z][a-z0-9_]*%|%(\\d+|[A-Za-z](?![A-Za-z0-9_]))");
    private static final String WARNING_PREFIX = "<black>[<gradient:#3079ff:#1abedc>Atlantis</gradient>]<red> ";

    /**
     * Checks that an entry gives its default text when no lang file was read.
     */
    @Test
    void everyEntryGivesItsDefault() {
        assertThat(Strings.Command.NotAPlayer.format().get()).isEqualTo("Only players can use this command!");
    }

    /**
     * Checks that no text of the lang file has a numbered or a one-letter placeholder.
     *
     * @throws IOException if the lang file cannot be read
     * @throws LangFile.ParseException if the lang file is not valid TOML
     */
    @Test
    void noTextHasAnOldPlaceholder() throws IOException, LangFile.ParseException {
        var found = new ArrayList<String>();
        readLangFile().entries().forEach((path, message) -> {
            for (var text : new String[] {message.text(), message.article(), message.plural()}) {
                var matcher = OLD_PLACEHOLDER.matcher(text);
                while (matcher.find()) {
                    if (matcher.group(1) != null) {
                        found.add(path + ": " + matcher.group());
                    }
                }
            }
        });

        assertThat(found).isEmpty();
    }

    /**
     * Checks that a warning starts with the warning prefix of Atlantis.
     */
    @Test
    void prefixesAreTheAtlantisPrefixes() {
        assertThat(Strings.General.Error.warning().get()).startsWith(WARNING_PREFIX);
    }

    /**
     * Checks that the text of unreadable player data has only the placeholder {@code player}.
     */
    @Test
    void placeholdersOfPlayerDataUnreadable() {
        assertThat(Strings.Command.PlayerDataUnreadable.placeholders()).containsExactly("player");
    }

    /**
     * Reads the lang file of Atlantis from the test class path.
     *
     * @return the lang file
     * @throws IOException if the lang file cannot be read
     * @throws LangFile.ParseException if the lang file is not valid TOML
     */
    private static LangFile readLangFile() throws IOException, LangFile.ParseException {
        try (var stream = Objects.requireNonNull(StringsTest.class.getResourceAsStream("/" + LangFile.PATH), LangFile.PATH)) {
            return LangFile.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
