package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.AddonTesting;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the queries of the pages that wait to open, {@link AtlantisUI#waitingPage}, {@link AtlantisUI#isOpenOrWaiting}
 * and {@link AtlantisUI#dropWaiting}, for a player who is not online.
 */
class WaitingPagesTest {

    /**
     * Starts each test with the mod loader of the test kit.
     */
    @BeforeEach
    void bootstrap() {
        Mods.resetForTesting();
        AddonTesting.bootstrap();
    }

    /**
     * Removes the mod loader of the test kit.
     */
    @AfterEach
    void reset() {
        Mods.resetForTesting();
    }

    /**
     * Checks that a page that waits is found and dropped by kind, and that a page of another kind stays.
     */
    @Test
    void aWaitingPageIsFoundAndDroppedByKind() {
        var player = AddonTesting.player();
        var page = new Kind();
        AddonTesting.waitToOpen(player, page);

        try {
            assertThat(AtlantisUI.waitingPage(player)).isSameAs(page);
            assertThat(AtlantisUI.openPage(player)).isNull();
            assertThat(AtlantisUI.isOpenOrWaiting(player, Kind.class::isInstance)).isTrue();
            assertThat(AtlantisUI.isOpenOrWaiting(player, Other.class::isInstance)).isFalse();
            assertThat(AtlantisUI.dropWaiting(player, Other.class::isInstance)).isFalse();
            assertThat(AtlantisUI.waitingPage(player)).isSameAs(page);
            assertThat(AtlantisUI.dropWaiting(player, Kind.class::isInstance)).isTrue();
            assertThat(AtlantisUI.waitingPage(player)).isNull();
            assertThat(AtlantisUI.dropWaiting(player, Kind.class::isInstance)).isFalse();
        } finally {
            AtlantisUI.dropWaiting(player, waiting -> true);
        }
    }

    /**
     * A page of one kind.
     */
    private static final class Kind implements Page {

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {}
    }

    /**
     * A page of another kind.
     */
    private static final class Other implements Page {

        @Override
        public PageOptions options(PlayerReference player) {
            return PageOptions.builder().build();
        }

        @Override
        public void addButtons(PlayerReference player, ButtonCollector buttons) {}
    }
}
