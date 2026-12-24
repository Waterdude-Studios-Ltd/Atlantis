package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.entity.player.Player;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the parts of {@link AtlantisUI} that need no server. The GameTests of {@code AtlantisUIGameTest} cover opens,
 * updates and refreshes for a player.
 */
class AtlantisUITest {

    /**
     * Checks that a refresh for a player who is not online builds nothing and opens nothing.
     */
    @Test
    void aRefreshForAPlayerWhoIsNotOnlineDoesNothing() {
        var builds = new AtomicInteger();
        Page page = new Page() {
            @Override
            public PageOptions options(PlayerReference player) {
                return PageOptions.builder().rows(1).build();
            }

            @Override
            public void addButtons(PlayerReference player, ButtonCollector buttons) {
                builds.incrementAndGet();
            }
        };

        assertThat(AtlantisUI.refresh((Player) null, page)).isFalse();
        assertThat(builds).hasValue(0);
    }
}
