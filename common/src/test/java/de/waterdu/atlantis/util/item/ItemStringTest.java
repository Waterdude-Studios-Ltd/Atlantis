package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how {@link ConfigurableItemStack} splits item strings into words and reads the values of processors.
 */
@MinecraftBootstrapped
class ItemStringTest {

    /**
     * Checks that a component block is one word, also with spaces and with braces in quoted text, and that a block
     * directly after the item ID is a word of its own.
     */
    @Test
    void componentBlocksAreOneWord() {
        var words = ConfigurableItemStack.splitWords("minecraft:diamond{\"minecraft:item_name\": '\"Smile :}\"', b: {c: 1}} x2 name:A");

        assertThat(words).containsExactly("minecraft:diamond", "{\"minecraft:item_name\": '\"Smile :}\"', b: {c: 1}}", "x2", "name:A");
    }

    /**
     * Checks that a brace inside a word that is not the first word and does not start the word stays in the word.
     */
    @Test
    void bracesInsideAWordStayInIt() {
        assertThat(ConfigurableItemStack.splitWords("minecraft:stone name:{hi}  lore:x")).containsExactly("minecraft:stone", "name:{hi}", "lore:x");
    }

    /**
     * Checks that values keep their colons and that {@code _} is a space unless it is escaped.
     */
    @Test
    void valuesKeepColonsAndTurnUnderscoresIntoSpaces() {
        assertThat(ConfigurableItemStack.Processor.value(new String[]{"lore", "Price:_5"})).isEqualTo("Price:_5");
        assertThat(ConfigurableItemStack.Processor.value(new String[]{"lore", "Price", "_5"})).isEqualTo("Price:_5");
        assertThat(ConfigurableItemStack.Processor.text("Price:_5")).isEqualTo("Price: 5");
        assertThat(ConfigurableItemStack.Processor.text("snake\\_case_name")).isEqualTo("snake_case name");
    }
}
