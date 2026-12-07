package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Tests {@link Colors}.
 */
@MinecraftBootstrapped
class ColorsTest {

    /**
     * Checks that there are 16 named colors, from black to white.
     */
    @Test
    void namedHoldsTheSixteenColorsInCodeOrder() {
        var named = Colors.named();

        assertEquals(16, named.size());
        assertEquals("<black>", named.getFirst());
        assertEquals("<light_purple>", named.get(13));
        assertEquals("<white>", named.getLast());
    }

    /**
     * Checks that a named color has a readable name, in any case, and that any other tag stays as it is.
     */
    @Test
    void friendlyNameNamesNamedColorsAndKeepsOtherTags() {
        assertEquals("Light Purple", Colors.friendlyName("<light_purple>"));
        assertEquals("Gold", Colors.friendlyName("<GOLD>"));
        assertEquals("<#ff5555>", Colors.friendlyName("<#ff5555>"));
    }

    /**
     * Checks that the next color goes round after white, and starts at black for any other tag.
     */
    @Test
    void nextCyclesThroughTheNamedColors() {
        assertEquals("<dark_blue>", Colors.next("<black>"));
        assertEquals("<black>", Colors.next("<white>"));
        assertEquals("<black>", Colors.next("<#ff5555>"));
        assertEquals("<black>", Colors.next(null));
    }

    /**
     * Checks that a named color shows as its wool, and any other tag as white wool.
     */
    @Test
    void woolShowsTheColor() {
        assertEquals(Blocks.MAGENTA_WOOL, Colors.wool("<light_purple>"));
        assertEquals(Blocks.LIGHT_GRAY_WOOL, Colors.wool("<gray>"));
        assertEquals(Blocks.WHITE_WOOL, Colors.wool("<#ff5555>"));
    }
}
