package de.waterdu.atlantis.lang;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests how {@link LangFile} reads the texts of a TOML lang file.
 */
class LangFileTest {

    private static final String SAMPLE = """
            not_a_player = "Only players can use this command!"

            [prefixes]
            prefix = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> "
            success = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> "
            warning = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> "

            [gym]
            doesnt_exist = "%facility% Gym does not exist!"

            [venue]
            no_data = "%facility_full_name% has no data for the difficulty %difficulty%."

            [time]
            day = { message = "%count% day", plural = "s" }
            """;

    /**
     * Checks that entries, groups and prefixes come in the order of the file, by their full paths.
     */
    @Test
    void readsEntriesGroupsAndPrefixesInFileOrder() throws LangFile.ParseException {
        var file = LangFile.parse(SAMPLE);

        assertThat(file.entries().keySet()).containsExactly(
                "not_a_player",
                LangFile.PREFIX,
                LangFile.SUCCESS,
                LangFile.WARNING,
                "gym.doesnt_exist",
                "venue.no_data",
                "time.day"
        );
        assertThat(file.entries().get(LangFile.SUCCESS).text()).isEqualTo("<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> ");
        assertThat(file.problems()).isEmpty();
    }

    /**
     * Checks that inline tables and standard tables with {@code message} both give an entry with its article and plural.
     */
    @Test
    void readsInlineAndStandardTableEntries() throws LangFile.ParseException {
        var standard = LangFile.parse("[time.day]\nmessage = \"%count% day\"\nplural = \"s\"").entries().get("time.day");
        var inline = LangFile.parse("[time]\nday = { message = \"%count% day\", article = \"a \" }").entries().get("time.day");

        assertThat(standard.text()).isEqualTo("%count% day");
        assertThat(standard.plural()).isEqualTo("s");
        assertThat(standard.article()).isEmpty();
        assertThat(inline.text()).isEqualTo("%count% day");
        assertThat(inline.article()).isEqualTo("a ");
        assertThat(inline.plural()).isEmpty();
    }

    /**
     * Checks that literal and multi-line strings give their text without escapes.
     */
    @Test
    void literalAndMultiLineStringsGiveTheSameText() throws LangFile.ParseException {
        var file = LangFile.parse("a = 'a\\b'\nb = \"\"\"x\ny\"\"\"\nc = \"\"\"\nx\ny\"\"\"\nd = \"x\\ny\"");

        assertThat(file.entries().get("a").text()).isEqualTo("a\\b");
        assertThat(file.entries().get("b").text()).isEqualTo("x\ny");
        assertThat(file.entries().get("c").text()).isEqualTo("x\ny");
        assertThat(file.entries().get("d").text()).isEqualTo("x\ny");
    }

    /**
     * Checks that a value that is not a text or a table is a problem and not an entry.
     */
    @Test
    void valueOfWrongTypeIsAProblemNotAnEntry() throws LangFile.ParseException {
        var file = LangFile.parse("a = 5\nb = \"x\"\n[g]\nc = [\"y\"]");

        assertThat(file.entries().keySet()).containsExactly("b");
        assertThat(file.problems()).hasSize(2);
        assertThat(file.problems().get(0)).startsWith("Skipped a:");
        assertThat(file.problems().get(1)).contains("g.c");
    }

    /**
     * Checks that a table with only the keys of a text names the value that is wrong, or the missing message.
     */
    @Test
    void aBrokenTextNamesItsWrongValue() throws LangFile.ParseException {
        var file = LangFile.parse("a = { message = \"x\", plural = 5 }\nb = { article = \"an \" }");

        assertThat(file.entries()).isEmpty();
        assertThat(file.problems()).containsExactly("Skipped a: its plural is a number, not a string.", "Skipped b: it has no message.");
    }

    /**
     * Checks that an array of tables is a problem, and that an empty key is shown in quotes.
     */
    @Test
    void anArrayOfTablesAndAnEmptyKeyAreProblems() throws LangFile.ParseException {
        var file = LangFile.parse("\"\" = \"x\"\n[[a]]\nb = \"y\"");

        assertThat(file.entries()).isEmpty();
        assertThat(file.problems()).hasSize(2);
        assertThat(file.problems().get(0)).startsWith("Skipped \"\": a key must");
        assertThat(file.problems().get(1)).isEqualTo("Skipped a: it is an array, not a text.");
    }

    /**
     * Checks that a string that is not closed gives an error that does not claim to know the exact line.
     */
    @Test
    void anUnclosedStringGivesTheLastLine() {
        assertThatThrownBy(() -> LangFile.parse("a = \"\"\"x\ny\nz"))
                .isInstanceOf(LangFile.ParseException.class)
                .hasMessageStartingWith("At or before line 3: ");
    }

    /**
     * Checks that a table with {@code message} and other keys is a group, in which {@code message} is a problem.
     */
    @Test
    void tableWithMessageAndOtherKeysIsAProblem() throws LangFile.ParseException {
        var file = LangFile.parse("[g]\nmessage = \"x\"\nother = \"y\"");

        assertThat(file.entries().keySet()).containsExactly("g.other");
        assertThat(file.problems()).singleElement().asString().contains("g.message");
    }

    /**
     * Checks that a group inside a group is read, and that {@code prefixes} is special only at the top level.
     */
    @Test
    void nestedGroupsAndNestedPrefixesAreGroups() throws LangFile.ParseException {
        var file = LangFile.parse("[menu.buttons]\nback = \"Back\"\n[menu.prefixes]\nother = \"x\"");

        assertThat(file.entries().keySet()).containsExactly("menu.buttons.back", "menu.prefixes.other");
        assertThat(file.problems()).isEmpty();
    }

    /**
     * Checks that a quoted key that is not a valid key is a problem, so that it cannot give the path of another text.
     */
    @Test
    void invalidKeyIsAProblem() throws LangFile.ParseException {
        var file = LangFile.parse("\"a.b\" = \"x\"\n[a]\nb = \"y\"\n\"C\" = \"z\"");

        assertThat(file.entries().keySet()).containsExactly("a.b");
        assertThat(file.entries().get("a.b").text()).isEqualTo("y");
        assertThat(file.problems()).hasSize(2);
        assertThat(file.problems().get(0)).contains("a.b");
        assertThat(file.problems().get(1)).contains("a.C");
    }

    /**
     * Checks that {@code prefixes} keeps only its three texts.
     */
    @Test
    void prefixesHoldOnlyTheThreePrefixes() throws LangFile.ParseException {
        var file = LangFile.parse("[prefixes]\nprefix = \"p\"\nother = \"o\"\nsuccess = { message = \"s\" }");

        assertThat(file.entries().keySet()).containsExactly(LangFile.PREFIX);
        assertThat(file.problems()).hasSize(2);
        assertThat(file.problems().get(0)).contains("prefixes.other");
        assertThat(file.problems().get(1)).contains(LangFile.SUCCESS);
    }

    /**
     * Checks that a byte order mark and Windows line endings, as Notepad saves them, change nothing.
     */
    @Test
    void byteOrderMarkAndCrlfAreIgnored() throws LangFile.ParseException {
        var file = LangFile.parse("\uFEFFa = \"x\"\r\nm = \"\"\"\r\nx\r\ny\"\"\"\r\nl = '''x\r\ny'''\r\ne = \"x\\r\\ny\"\r\n[g]\r\nb = \"y\"\r\n");

        assertThat(file.entries().keySet()).containsExactly("a", "m", "l", "e", "g.b");
        assertThat(file.entries().get("a").text()).isEqualTo("x");
        assertThat(file.entries().get("m").text()).isEqualTo("x\ny");
        assertThat(file.entries().get("l").text()).isEqualTo("x\ny");
        assertThat(file.entries().get("e").text()).isEqualTo("x\r\ny");
        assertThat(file.entries().get("g.b").text()).isEqualTo("y");
    }

    /**
     * Checks that a TOML error throws an exception that names the line of the error.
     */
    @Test
    void syntaxErrorThrowsWithTheLine() {
        assertThatThrownBy(() -> LangFile.parse("a = \"x\"\na = \"y\""))
                .isInstanceOf(LangFile.ParseException.class)
                .hasMessageStartingWith("At or before line 2: ");
        assertThatThrownBy(() -> LangFile.parse("a = \"x\"\r\nb = \"y\"\r\n\r\nc = \"z\" d\r\n"))
                .isInstanceOf(LangFile.ParseException.class)
                .hasMessageStartingWith("At or before line 4: ");
    }

    /**
     * Checks that a dotted key through a value that is not a table throws the checked exception, not the unchecked
     * exception of the TOML parser.
     */
    @Test
    void dottedKeyThroughTextThrowsParseException() {
        assertThatThrownBy(() -> LangFile.parse("[gym.leader]\nname = \"x\"\n[gym]\nleader.name.first = \"y\"\n"))
                .isInstanceOf(LangFile.ParseException.class)
                .hasMessageStartingWith("At or before line 4: ");
    }

    /**
     * Checks that the entries cannot be changed.
     */
    @Test
    void entriesAreUnmodifiable() throws LangFile.ParseException {
        var entries = LangFile.parse("a = \"x\"").entries();

        assertThatThrownBy(() -> entries.remove("a")).isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * Checks that the paths in only one of two files are listed in order, and that a missing file has no paths.
     */
    @Test
    void addedOrRemovedListsDifferentPaths() throws LangFile.ParseException {
        var current = LangFile.parse("a = \"x\"\n[g]\nc = \"z\"\nb = \"y\"");
        var next = LangFile.parse("a = \"x\"\n[g]\nc = \"z\"");
        var other = LangFile.parse("a = \"x\"\n[g]\nd = \"y\"");

        assertThat(LangFile.addedOrRemoved(current, next)).containsExactly("g.b");
        assertThat(LangFile.addedOrRemoved(next, other)).containsExactly("g.c", "g.d");
        assertThat(LangFile.addedOrRemoved(null, next)).containsExactly("a", "g.c");
        assertThat(LangFile.addedOrRemoved(current, null)).containsExactly("a", "g.b", "g.c");
        assertThat(LangFile.addedOrRemoved(null, null)).isEmpty();
    }
}
