package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.SequencedMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link LangMerge} merges the texts of an owner with new defaults.
 */
class LangMergeTest {

    /**
     * Checks that without an owner file the merge gives the defaults and no changed texts.
     */
    @Test
    void noOwnerFileGivesTheDefaults() {
        var defaults = texts("a", "one", "b", "two");

        var result = LangMerge.merge(defaults, null, null);

        assertThat(result.merged().keySet()).containsExactly("a", "b");
        assertThat(result.merged().get("a").text()).isEqualTo("one");
        assertThat(result.merged().get("b").text()).isEqualTo("two");
        assertThat(result.changed()).isEmpty();
        assertThat(result.unknown()).isEmpty();
        assertThat(result.extraPlaceholders()).isEmpty();
    }

    /**
     * Checks that a text that the owner changed from its recorded default stays.
     */
    @Test
    void ownerTextIsKept() {
        var result = LangMerge.merge(texts("a", "new"), texts("a", "mine"), texts("a", "old"));

        assertThat(result.merged().get("a").text()).isEqualTo("mine");
        assertThat(result.changed()).containsExactly("a");
    }

    /**
     * Checks that a text that is the same as its recorded default gets the new default.
     */
    @Test
    void unchangedTextGetsTheNewDefault() {
        var result = LangMerge.merge(texts("a", "new"), texts("a", "old"), texts("a", "old"));

        assertThat(result.merged().get("a").text()).isEqualTo("new");
        assertThat(result.changed()).isEmpty();
    }

    /**
     * Checks that without a record only a text that is the same as the new default counts as not changed.
     */
    @Test
    void withoutARecordOnlyTheSameTextCountsAsUnchanged() {
        var result = LangMerge.merge(texts("a", "new", "b", "default"), texts("a", "new", "b", "x"), null);

        assertThat(result.merged().get("a").text()).isEqualTo("new");
        assertThat(result.merged().get("b").text()).isEqualTo("x");
        assertThat(result.changed()).containsExactly("b");
    }

    /**
     * Checks that an owner who deletes the prefixes table or a group gets the defaults of those texts back.
     */
    @Test
    void missingOwnerTextsGetTheirDefaults() {
        var defaults = texts(
                "not_a_player", "Only players can use this command!",
                LangFile.PREFIX, "[P] ",
                LangFile.SUCCESS, "[S] ",
                LangFile.WARNING, "[W] ",
                "g.one", "One",
                "g.two", "Two"
        );
        var owner = texts("not_a_player", "Players only!");

        var result = LangMerge.merge(defaults, owner, defaults);

        assertThat(result.merged().keySet()).containsExactly("not_a_player", LangFile.PREFIX, LangFile.SUCCESS, LangFile.WARNING, "g.one", "g.two");
        assertThat(result.merged().get("not_a_player").text()).isEqualTo("Players only!");
        assertThat(result.merged().get(LangFile.PREFIX).text()).isEqualTo("[P] ");
        assertThat(result.merged().get(LangFile.SUCCESS).text()).isEqualTo("[S] ");
        assertThat(result.merged().get(LangFile.WARNING).text()).isEqualTo("[W] ");
        assertThat(result.merged().get("g.one").text()).isEqualTo("One");
        assertThat(result.merged().get("g.two").text()).isEqualTo("Two");
        assertThat(result.changed()).containsExactly("not_a_player");
    }

    /**
     * Checks that owner paths without a default are listed and left out of the merge.
     */
    @Test
    void unknownOwnerKeysAreListedAndDropped() {
        var result = LangMerge.merge(texts("a", "one"), texts("a", "one", "z", "x"), null);

        assertThat(result.unknown()).containsExactly("z");
        assertThat(result.merged()).doesNotContainKey("z");
    }

    /**
     * Checks that a placeholder that an owner text has and its default does not is reported.
     */
    @Test
    void extraPlaceholderIsReported() {
        var result = LangMerge.merge(texts("g.path", "%a%"), texts("g.path", "%a% %b%"), null);

        assertThat(result.extraPlaceholders()).containsOnlyKeys("g.path");
        assertThat(result.extraPlaceholders().get("g.path")).containsExactly("b");
    }

    /**
     * Checks that an owner who changes only the plural keeps the change.
     */
    @Test
    void articleOrPluralChangeCountsAsAChange() {
        var defaults = map("a", Message.of("%count% day").withPlural("s"));
        var owner = map("a", Message.of("%count% day").withPlural("es"));

        var result = LangMerge.merge(defaults, owner, defaults);

        assertThat(result.merged().get("a").plural()).isEqualTo("es");
        assertThat(result.changed()).containsExactly("a");
    }

    /**
     * Checks that the merge copies each message, so that it shares no mutable instance with its inputs.
     */
    @Test
    void mergedMessagesAreCopies() {
        var defaults = texts("a", "one", "b", "two");
        var owner = texts("b", "mine");

        var result = LangMerge.merge(defaults, owner, null);

        assertThat(result.merged().get("a")).isNotSameAs(defaults.get("a"));
        assertThat(result.merged().get("b")).isNotSameAs(owner.get("b"));
    }

    /**
     * Checks that {@link LangMerge#same(Message, Message)} compares the text, the article and the plural.
     */
    @Test
    void sameComparesTextArticleAndPlural() {
        assertThat(LangMerge.same(Message.of("x"), Message.of("x"))).isTrue();
        assertThat(LangMerge.same(Message.of("x"), Message.of("y"))).isFalse();
        assertThat(LangMerge.same(Message.of("x").withArticle("a "), Message.of("x"))).isFalse();
        assertThat(LangMerge.same(Message.of("x").withPlural("s"), Message.of("x"))).isFalse();
    }

    /**
     * Makes a map of plain texts from pairs of paths and texts.
     *
     * @param pairs each path followed by its text
     * @return the map, in the order of the pairs
     */
    private static SequencedMap<String, Message> texts(String... pairs) {
        var map = new LinkedHashMap<String, Message>();
        for (var i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], Message.of(pairs[i + 1]));
        }

        return map;
    }

    /**
     * Makes a map with one message.
     *
     * @param path the path of the message
     * @param message the message
     * @return the map
     */
    private static SequencedMap<String, Message> map(String path, Message message) {
        var map = new LinkedHashMap<String, Message>();
        map.put(path, message);

        return map;
    }
}
