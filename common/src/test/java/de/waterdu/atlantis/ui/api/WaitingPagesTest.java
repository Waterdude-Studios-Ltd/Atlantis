package de.waterdu.atlantis.ui.api;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.testing.TineTesting;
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
        TineTesting.bootstrap();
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
        var player = TineTesting.player();
        var page = new Kind();
        AtlantisUI.FUTURE_OPEN.put(player.uuid(), page);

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
            AtlantisUI.FUTURE_OPEN.remove(player.uuid());
        }
    }

    /**
     * Checks that the marker that closes a page is not a page that waits, and that no filter drops it.
     */
    @Test
    void theClosureMarkerIsNotAWaitingPage() {
        var player = TineTesting.player();
        AtlantisUI.FUTURE_OPEN.put(player.uuid(), Page.CLOSURE_PAGE);

        try {
            assertThat(AtlantisUI.waitingPage(player)).isNull();
            assertThat(AtlantisUI.isOpenOrWaiting(player, page -> true)).isFalse();
            assertThat(AtlantisUI.dropWaiting(player, page -> true)).isFalse();
            assertThat(AtlantisUI.FUTURE_OPEN.get(player.uuid())).isSameAs(Page.CLOSURE_PAGE);
        } finally {
            AtlantisUI.FUTURE_OPEN.remove(player.uuid());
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
