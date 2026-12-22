package de.waterdu.atlantis.gametest.ui;

import de.waterdu.atlantis.ui.internal.PageClock;
import net.minecraft.server.level.ServerPlayer;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The time of the clicks of one player. It moves only when the test moves it, so a slow server changes neither the rate of
 * a click nor a confirmation.
 */
final class TestClock {

    private final AtomicLong millis = new AtomicLong(System.currentTimeMillis());

    /**
     * Creates a clock that stands still. Use {@link #of}.
     */
    private TestClock() {}

    /**
     * Gives a player a clock of its own for the rest of the run.
     *
     * @param player the player
     * @return the clock
     */
    static TestClock of(ServerPlayer player) {
        var clock = new TestClock();
        PageClock.setForTesting(player.getUUID(), clock.millis::get);
        return clock;
    }

    /**
     * Moves the time forward.
     *
     * @param millis the time in milliseconds
     */
    void advance(long millis) {
        this.millis.addAndGet(millis);
    }
}
