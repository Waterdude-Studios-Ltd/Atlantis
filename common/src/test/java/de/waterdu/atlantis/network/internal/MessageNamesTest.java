package de.waterdu.atlantis.network.internal;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link MessageNames}.
 */
class MessageNamesTest {

    /**
     * Checks that the path rule of the names agrees with {@link ResourceLocation#isValidPath} for every character.
     */
    @Test
    void pathRuleIsTheRuleOfResourceLocation() {
        for (var c = Character.MIN_VALUE; c < Character.MAX_VALUE; c++) {
            var name = "a" + c + "b";

            assertThat(MessageNames.isValidPath(name)).as("character %d", (int) c).isEqualTo(ResourceLocation.isValidPath(name));
        }
    }

    /**
     * Checks that class names become snake case, with a run of capitals as one word.
     */
    @Test
    void snakeCaseSplitsWords() {
        assertThat(MessageNames.snakeCase("PointsChanged")).isEqualTo("points_changed");
        assertThat(MessageNames.snakeCase("HTTPServerReady")).isEqualTo("http_server_ready");
        assertThat(MessageNames.snakeCase("Sync2")).isEqualTo("sync2");
        assertThat(MessageNames.snakeCase("A")).isEqualTo("a");
    }
}
