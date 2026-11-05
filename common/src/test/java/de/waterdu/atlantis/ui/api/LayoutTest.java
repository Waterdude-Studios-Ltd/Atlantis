package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.util.item.ConfigurableItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Layout} and its button data.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class LayoutTest {

    /**
     * Checks that the copy methods of the button data use their arguments.
     */
    @Test
    void dataCopiesUseTheirArguments() {
        var data = Layout.Data.of(1, 0, Layout.ActionKey.NONE, "minecraft:stone", "name");
        var item = ConfigurableItemStack.of("minecraft:dirt");

        assertThat(data.action(Layout.ActionKey.NEXT_PAGE).action()).isEqualTo(Layout.ActionKey.NEXT_PAGE);
        assertThat(data.item(item).item()).isSameAs(item);
    }
}
