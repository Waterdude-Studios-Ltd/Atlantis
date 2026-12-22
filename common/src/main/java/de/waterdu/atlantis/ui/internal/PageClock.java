package de.waterdu.atlantis.ui.internal;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Gives the time of the clicks on pages. A test can give a player a clock of its own, so that a slow machine does not
 * change what its clicks do.
 */
@ApiStatus.Internal
public final class PageClock {

    private static final Map<UUID, LongSupplier> CLOCKS = new ConcurrentHashMap<>();

    private PageClock() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the current time for a player.
     *
     * @param player the UUID of the player
     * @return the time, in milliseconds since the epoch
     */
    public static long millis(UUID player) {
        var clock = CLOCKS.get(player);
        return clock == null ? System.currentTimeMillis() : clock.getAsLong();
    }

    /**
     * Gets the current time for a player, for the measurement of durations.
     *
     * @param player the UUID of the player
     * @return the time, in nanoseconds from an unknown origin
     */
    static long nanos(UUID player) {
        var clock = CLOCKS.get(player);
        return clock == null ? System.nanoTime() : TimeUnit.MILLISECONDS.toNanos(clock.getAsLong());
    }

    /**
     * Gives a player a clock of its own. Use only in tests.
     *
     * @param player the UUID of the player
     * @param clock gives the time in milliseconds, or {@code null} to use the real time again
     */
    @VisibleForTesting
    public static void setForTesting(UUID player, @Nullable LongSupplier clock) {
        if (clock == null) {
            CLOCKS.remove(player);
        } else {
            CLOCKS.put(player, clock);
        }
    }
}
