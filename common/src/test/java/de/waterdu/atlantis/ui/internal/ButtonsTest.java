package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.ui.api.PageOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Buttons} without a player.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class ButtonsTest {

    /**
     * Checks that a group count of 0 still makes the base group.
     */
    @Test
    void aGroupCountOfZeroStillMakesTheBaseGroup() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 0, null);

        assertThat(buttons.baseGroup()).isNotNull();
    }

    /**
     * Checks that the given number of groups is made at the start.
     */
    @Test
    void theGivenNumberOfGroupsIsMade() {
        var buttons = new Buttons(PageOptions.defaults(), 27, 3, null);

        assertThat(buttons.groupCount()).isEqualTo(3);
    }
}
