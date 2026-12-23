package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link LangWriter} writes an owner lang file.
 */
class LangWriterTest {

    private static final String PREFIX = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> ";
    private static final String SUCCESS = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> ";
    private static final String WARNING = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> ";

    /**
     * Checks that the owner example of the spec is written exactly as the spec shows it.
     */
    @Test
    void writesTheSpecExample() {
        var defaults = texts(
                "not_a_player", "Only players can use this command!",
                LangFile.PREFIX, PREFIX,
                LangFile.SUCCESS, SUCCESS,
                LangFile.WARNING, WARNING,
                "gym.doesnt_exist", "%facility% Gym does not exist!"
        );
        var texts = new LinkedHashMap<>(defaults);
        texts.put("gym.doesnt_exist", Message.of("%facility% Arena does not exist!"));

        var toml = LangWriter.write("aquagyms", texts, defaults, Set.of("gym.doesnt_exist"));

        assertThat(toml).isEqualTo("""
                # The texts of aquagyms. Texts use MiniMessage tags. A %name% placeholder is filled in by the mod: keep it, or the
                # value is not shown. Atlantis rewrites this file and its comments when it loads; other comments are not kept.

                not_a_player = "Only players can use this command!"

                [prefixes]
                # Put in front of information messages.
                prefix = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> "
                # Put in front of success messages.
                success = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> "
                # Put in front of warning and error messages.
                warning = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> "

                [gym]
                # Placeholders: %facility%
                # Default: "%facility% Gym does not exist!"
                doesnt_exist = "%facility% Arena does not exist!"
                """);
    }

    /**
     * Checks that top-level texts come before every table, also when the map lists them after a group.
     */
    @Test
    void topLevelEntriesComeBeforeTables() {
        var texts = texts(
                "gym.join", "Joined.",
                "first", "One",
                "gym.leave", "Left.",
                "second", "Two"
        );

        var toml = LangWriter.write("mod", texts, texts, Set.of());

        assertThat(body(toml)).isEqualTo("""
                first = "One"

                second = "Two"

                [gym]
                join = "Joined."
                leave = "Left."
                """);
    }

    /**
     * Checks that groups get one table each, in the order of their first text, and that a group with only sub-groups
     * gets no table.
     */
    @Test
    void nestedGroupsGetDottedTables() throws LangFile.ParseException {
        var texts = texts(
                "a.b.c", "C",
                "a.d", "D",
                "x.y.z", "Z"
        );

        var toml = LangWriter.write("mod", texts, texts, Set.of());

        assertThat(body(toml)).isEqualTo("""
                [a.b]
                c = "C"

                [a]
                d = "D"

                [x.y]
                z = "Z"
                """);
        assertThat(LangFile.parse(toml).entries().keySet()).containsExactly("a.b.c", "a.d", "x.y.z");
    }

    /**
     * Checks that a text with an article or a plural is an inline table.
     */
    @Test
    void articleOrPluralIsAnInlineTable() throws LangFile.ParseException {
        var texts = new LinkedHashMap<String, Message>();
        texts.put("time.day", Message.of("%count% day").withPlural("s"));
        texts.put("time.item", Message.of("item").withArticle("an "));

        var toml = LangWriter.write("mod", texts, texts, Set.of());

        assertThat(body(toml)).isEqualTo("""
                [time]
                # Placeholders: %count%
                day = { message = "%count% day", plural = "s" }
                item = { message = "item", article = "an " }
                """);
        var read = LangFile.parse(toml).entries();
        assertThat(read.get("time.day").plural()).isEqualTo("s");
        assertThat(read.get("time.item").article()).isEqualTo("an ");
    }

    /**
     * Checks that a text with a line break is a multi-line string that reads back the same.
     */
    @Test
    void multiLineTextUsesTripleQuotes() throws LangFile.ParseException {
        var texts = texts("info", "a\nb");

        var toml = LangWriter.write("mod", texts, texts, Set.of());

        assertThat(body(toml)).isEqualTo("""
                info = \"""
                a
                b\"""
                """);
        assertThat(LangFile.parse(toml).entries().get("info").text()).isEqualTo("a\nb");
    }

    /**
     * Checks that texts with quotes, backslashes, line breaks, control characters, non-ASCII characters, colors and
     * TOML delimiters are read back unchanged.
     */
    @Test
    void roundTripKeepsEveryText() throws LangFile.ParseException {
        var samples = List.of(
                "Say \"hi\"",
                "C:\\path\\",
                "\\n is not a line break",
                "first\nsecond",
                "\nstarts and ends with a line break\n",
                "line\r\nwith CRLF",
                "lone\rcarriage return",
                "tab\there",
                "bell\u0007 and delete\u007F and null\u0000",
                "♆ Trident 😀",
                "<#55FFFF>color</#55FFFF> &cred",
                "'''single'''",
                "\"\"\"",
                "\"\"\"\"\"\"\"",
                "quote at end\"",
                "two quotes at end\"\"",
                "line\nthen quote\"",
                "line\nthen two quotes\"\"",
                "line\nthen three \"\"\" quotes",
                "line\nthen seven \"\"\"\"\"\"\" quotes\"\"\"",
                "line\nwith \\ backslash\\",
                "line\nwith\ttab and \u0001 and \u007F and \r",
                "line\n♆ 😀",
                ""
        );
        var texts = new LinkedHashMap<String, Message>();
        for (var i = 0; i < samples.size(); i++) {
            texts.put("group.text_" + i, Message.of(samples.get(i)));
        }

        texts.put("group.with_article", Message.of("a\nb\"").withArticle("an \"\\\n").withPlural("s\u0001"));
        texts.put("top", Message.of("top\n\"\"\""));

        var toml = LangWriter.write("mod", texts, texts, texts.keySet());
        var read = LangFile.parse(toml);

        assertThat(read.problems()).isEmpty();
        assertThat(read.entries().keySet()).containsExactlyInAnyOrderElementsOf(texts.keySet());
        for (var entry : texts.entrySet()) {
            var message = read.entries().get(entry.getKey());
            assertThat(LangMerge.same(message, entry.getValue()))
                    .as("%s: %s", entry.getKey(), entry.getValue().text())
                    .isTrue();
        }
    }

    /**
     * Checks that the {@code Default:} comment of a text with an article and a plural is a value that the owner can copy.
     */
    @Test
    void theDefaultCommentHasTheArticleAndThePlural() {
        var defaults = new LinkedHashMap<String, Message>();
        defaults.put("item", Message.of("item").withArticle("an ").withPlural("s"));
        var texts = new LinkedHashMap<String, Message>();
        texts.put("item", Message.of("thing"));

        assertThat(LangWriter.write("m", texts, defaults, Set.of("item")))
                .contains("# Default: { message = \"item\", article = \"an \", plural = \"s\" }\nitem = \"thing\"\n");
    }

    /**
     * Checks that a {@code Default:} comment, copied behind the key, reads back as the default, also with characters
     * that need an escape.
     */
    @Test
    void theDefaultCommentReadsBackAsTheDefault() throws LangFile.ParseException {
        var fallback = Message.of("a\nb \"c\" \\ \u0001").withArticle("an \"\t").withPlural("s\r\u007F");
        var defaults = new LinkedHashMap<String, Message>();
        defaults.put("item", fallback);

        var toml = LangWriter.write("mod", texts("item", "Mine"), defaults, Set.of("item"));
        var comment = toml.lines().filter(line -> line.startsWith("# Default: ")).findFirst().orElseThrow();
        var read = LangFile.parse("item = " + comment.substring("# Default: ".length()) + "\n").entries().get("item");

        assertThat(LangMerge.same(read, fallback)).as(comment).isTrue();
    }

    /**
     * Checks that only changed texts get a {@code Default:} comment, which shows a line break as {@code \n}.
     */
    @Test
    void defaultCommentOnlyForChangedTexts() {
        var defaults = texts(
                "changed", "Old\ntext",
                "same", "Same",
                "other", "Other"
        );
        var texts = new LinkedHashMap<>(defaults);
        texts.put("changed", Message.of("New"));
        texts.put("other", Message.of("Mine"));

        var toml = LangWriter.write("mod", texts, defaults, Set.of("changed"));

        assertThat(body(toml)).isEqualTo("""
                # Default: "Old\\ntext"
                changed = "New"

                same = "Same"

                other = "Mine"
                """);
    }

    /**
     * Checks that a prefix gets its fixed comment and a {@code Default:} comment when changed, but no
     * {@code Placeholders:} comment.
     */
    @Test
    void changedPrefixGetsItsDefault() {
        var defaults = texts(
                LangFile.PREFIX, "%p% ",
                LangFile.SUCCESS, "+ ",
                LangFile.WARNING, "! "
        );
        var texts = new LinkedHashMap<>(defaults);
        texts.put(LangFile.PREFIX, Message.of("> "));

        var toml = LangWriter.write("mod", texts, defaults, Set.of(LangFile.PREFIX));

        assertThat(body(toml)).isEqualTo("""
                [prefixes]
                # Put in front of information messages.
                # Default: "%p% "
                prefix = "> "
                # Put in front of success messages.
                success = "+ "
                # Put in front of warning and error messages.
                warning = "! "
                """);
    }

    /**
     * Checks that the {@code Placeholders:} comment lists the names of the text, the article and the plural of the
     * default, in the order that they first occur.
     */
    @Test
    void placeholdersCommentListsEachNameOnce() {
        var defaults = new LinkedHashMap<String, Message>();
        defaults.put("give", Message.of("%player% got %count% %item%").withArticle("%count% ").withPlural("%suffix%"));
        var texts = texts("give", "Given.");

        var toml = LangWriter.write("mod", texts, defaults, Set.of());

        assertThat(body(toml)).startsWith("# Placeholders: %player%, %count%, %item%, %suffix%\n");
    }

    /**
     * Checks that a text without a default is written without comments.
     */
    @Test
    void textWithoutADefaultHasNoComments() {
        var texts = texts("lost", "%x% Lost");

        var toml = LangWriter.write("mod", texts, texts("other", "Other"), Set.of("lost"));

        assertThat(body(toml)).isEqualTo("""
                lost = "%x% Lost"
                """);
    }

    /**
     * Removes the two header lines and the blank line after them.
     *
     * @param toml the written file
     * @return the rest of the file
     */
    private static String body(String toml) {
        var lines = toml.split("\n", 4);
        assertThat(lines[0]).startsWith("# The texts of ");
        assertThat(lines[2]).isEmpty();

        return lines[3];
    }

    /**
     * Makes an ordered map of messages from paths and texts.
     *
     * @param pairs each path followed by its text
     * @return the messages by path, in the order given
     */
    private static SequencedMap<String, Message> texts(String... pairs) {
        var map = new LinkedHashMap<String, Message>();
        for (var i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], Message.of(pairs[i + 1]));
        }

        return map;
    }
}
