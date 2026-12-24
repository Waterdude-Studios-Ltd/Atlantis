package de.waterdu.atlantis.ui.internal;

import de.waterdu.atlantis.ui.api.page.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the states of the lock of a click.
 */
class ClickLocksTest {

    private static final String ADDON = "example";

    private final UUID player = UUID.randomUUID();
    private final Page page = new Page() {};

    /**
     * Removes the lock.
     */
    @AfterEach
    void release() {
        ClickLocks.release(this.player);
    }

    /**
     * Checks that only an update that started after the handlers ended releases the player.
     */
    @Test
    void onlyALaterUpdateReleases() {
        var before = ClickLocks.startUpdate(this.player);
        var lock = ClickLocks.lock(this.player, this.page, ADDON, 0);
        var during = ClickLocks.startUpdate(this.player);
        ClickLocks.end(lock, true);
        before.run();
        during.run();

        assertThat(ClickLocks.isLocked(this.player, 0)).isTrue();

        ClickLocks.startUpdate(this.player).run();

        assertThat(ClickLocks.isLocked(this.player, 0)).isFalse();
    }

    /**
     * Checks that a handler that runs too long no longer locks the player, and that its late end leaves the lock of the
     * next click alone.
     */
    @Test
    void anOldLockExpiresAndItsEndChangesNothing() {
        var old = ClickLocks.lock(this.player, this.page, ADDON, 0);

        assertThat(ClickLocks.isLocked(this.player, ClickLocks.MAX_AGE_NANOS - 1)).isTrue();
        assertThat(ClickLocks.isLocked(this.player, ClickLocks.MAX_AGE_NANOS)).isFalse();

        ClickLocks.lock(this.player, this.page, ADDON, ClickLocks.MAX_AGE_NANOS);
        ClickLocks.end(old, true);
        ClickLocks.startUpdate(this.player).run();
        ClickLocks.end(old, false);

        assertThat(ClickLocks.isLocked(this.player, ClickLocks.MAX_AGE_NANOS)).isTrue();
    }

    /**
     * Checks that a close keeps the lock while the handlers run, and removes it when they ended.
     */
    @Test
    void aCloseReleasesOnlyAnEndedLock() {
        var running = ClickLocks.lock(this.player, this.page, ADDON, 0);
        ClickLocks.releaseEnded(this.player);

        assertThat(ClickLocks.isLocked(this.player, 0)).isTrue();

        ClickLocks.end(running, false);

        assertThat(ClickLocks.isLocked(this.player, 0)).isFalse();

        ClickLocks.end(ClickLocks.lock(this.player, this.page, ADDON, 0), true);
        ClickLocks.releaseEnded(this.player);

        assertThat(ClickLocks.isLocked(this.player, 0)).isFalse();
    }

    /**
     * Checks that the same page object keeps the lock of a running handler, and that another page object releases it.
     */
    @Test
    void anotherPageObjectReleases() {
        ClickLocks.lock(this.player, this.page, ADDON, 0);
        ClickLocks.releaseFor(this.player, this.page);

        assertThat(ClickLocks.isLocked(this.player, 0)).isTrue();

        ClickLocks.releaseFor(this.player, new Page() {});

        assertThat(ClickLocks.isLocked(this.player, 0)).isFalse();
    }

    /**
     * Checks that a teardown removes the locks of the addon in each state, and no other lock.
     */
    @Test
    void aTeardownReleasesTheLocksOfTheAddon() {
        ClickLocks.lock(this.player, this.page, ADDON, 0);
        ClickLocks.releaseOwnedBy("other");

        assertThat(ClickLocks.isLocked(this.player, 0)).isTrue();

        ClickLocks.releaseOwnedBy(ADDON);

        assertThat(ClickLocks.isLocked(this.player, 0)).isFalse();
    }
}
