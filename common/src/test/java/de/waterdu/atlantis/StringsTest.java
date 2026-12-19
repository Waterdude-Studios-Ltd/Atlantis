package de.waterdu.atlantis;

import de.waterdu.atlantis.lang.LangEntry;
import de.waterdu.atlantis.lang.LangFile;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.util.text.Placeholder;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    private static final String LEGACY_CODES = "0123456789abcdefklmnorABCDEFKLMNOR";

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
     * Checks that the texts of the lang file and the defaults of the settings of Atlantis are written with tags,
     * without a legacy code.
     *
     * @throws IOException if the lang file cannot be read
     * @throws LangFile.ParseException if the lang file is not valid TOML
     */
    @Test
    void noTextHasALegacyCode() throws IOException, LangFile.ParseException {
        var found = new ArrayList<String>();
        readLangFile().entries().forEach((path, message) -> {
            for (var text : new String[] {message.text(), message.article(), message.plural()}) {
                legacyCodes(text).forEach(code -> found.add(path + ": " + code));
            }
        });

        assertThat(found).isEmpty();
        assertThat(AddonTesting.legacyCodes(Settings.class)).isEmpty();
    }

    /**
     * Checks that each placeholder of a text is declared once in {@link Placeholders}, and that each constant of
     * {@link Placeholders} is used by a text.
     *
     * @throws IOException if the lang file cannot be read
     * @throws LangFile.ParseException if the lang file is not valid TOML
     * @throws IllegalAccessException if a constant cannot be read
     */
    @Test
    void eachPlaceholderIsDeclaredOnce() throws IOException, LangFile.ParseException, IllegalAccessException {
        var declared = new HashSet<String>();
        for (var field : Placeholders.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == Placeholder.class) {
                assertThat(declared.add(((Placeholder) field.get(null)).name())).as(field.getName()).isTrue();
            }
        }

        var used = new HashSet<String>();
        for (var message : readLangFile().entries().values()) {
            used.addAll(Placeholder.names(message.text()));
            used.addAll(Placeholder.names(message.article()));
            used.addAll(Placeholder.names(message.plural()));
        }

        assertThat(declared).isEqualTo(used);
        assertThat(Strings.Command.HelpLineWithDescription.placeholders()).containsExactly("command", "usage", "description");
    }

    /**
     * Checks that {@link Strings} has one constant for each text of the lang file, except the prefixes, and that the
     * default of each constant, with its article, plural and each prefix, is the text of the lang file.
     *
     * @throws IOException if the lang file cannot be read
     * @throws LangFile.ParseException if the lang file is not valid TOML
     * @throws IllegalAccessException if a constant cannot be read
     */
    @Test
    void eachConstantMatchesTheLangFile() throws IOException, LangFile.ParseException, IllegalAccessException {
        var texts = readLangFile().entries();
        var constants = new HashMap<String, LangEntry>();
        collectEntries(Strings.class, constants);

        var paths = new HashSet<>(texts.keySet());
        paths.removeAll(List.of(LangFile.PREFIX, LangFile.SUCCESS, LangFile.WARNING));
        assertThat(constants.keySet()).isEqualTo(paths);

        constants.forEach((path, entry) -> {
            var form = entry.article().plural(true);
            var text = texts.get(path).get(true, true).get();
            assertThat(form.prefixed().get()).as(path).isEqualTo(texts.get(LangFile.PREFIX).get(false, false).get() + text);
            assertThat(form.success().get()).as(path).isEqualTo(texts.get(LangFile.SUCCESS).get(false, false).get() + text);
            assertThat(form.warning().get()).as(path).isEqualTo(texts.get(LangFile.WARNING).get(false, false).get() + text);
        });
    }

    /**
     * Collects the {@link LangEntry} constants of a class and of its nested classes, by path.
     *
     * @param holder the class
     * @param entries the map to put each constant in
     * @throws IllegalAccessException if a constant cannot be read
     */
    private static void collectEntries(Class<?> holder, Map<String, LangEntry> entries) throws IllegalAccessException {
        for (var field : holder.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == LangEntry.class) {
                var entry = (LangEntry) field.get(null);
                assertThat(entries.put(entry.path(), entry)).as(entry.path()).isNull();
            }
        }

        for (var nested : holder.getDeclaredClasses()) {
            collectEntries(nested, entries);
        }
    }

    /**
     * Finds the legacy codes in a text, from left to right, by the rule of {@link AddonTesting#legacyCodes(Class)}.
     *
     * @param text the text
     * @return each code as it is written, such as {@code &c} or {@code &#ff0000}
     */
    private static List<String> legacyCodes(String text) {
        var codes = new ArrayList<String>();
        var index = 0;
        while (index < text.length() - 1) {
            var c = text.charAt(index);
            var next = text.charAt(index + 1);
            if (c == '&' && next == '&') {
                index += 2;
                continue;
            }

            if ((c == '&' || c == '§') && next == '#' && text.length() >= index + 8 && text.substring(index + 2, index + 8).chars().allMatch(digit -> Character.digit(digit, 16) >= 0)) {
                codes.add(text.substring(index, index + 8));
                index += 8;
                continue;
            }

            if ((c == '&' || c == '§') && LEGACY_CODES.indexOf(next) >= 0) {
                codes.add(text.substring(index, index + 2));
                index += 2;
                continue;
            }

            index++;
        }

        return codes;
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
