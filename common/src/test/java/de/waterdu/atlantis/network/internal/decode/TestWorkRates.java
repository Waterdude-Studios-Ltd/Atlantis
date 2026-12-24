package de.waterdu.atlantis.network.internal.decode;

import de.waterdu.atlantis.network.internal.frame.ConnectionFrames;
import de.waterdu.atlantis.network.internal.frame.ReceiveRate;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Changes the {@link WorkRate} of a player for a test outside this package.
 */
public final class TestWorkRates {

    /**
     * Prevents instantiation.
     */
    private TestWorkRates() {}

    /**
     * Takes all decode time of a player and as much debt as there can be, so that no decode starts for some seconds on any
     * machine.
     *
     * @param connection the frame state of a connection of the player
     * @param player the UUID of the player
     */
    public static void useUp(ConnectionFrames connection, UUID player) {
        var rate = ReceiveRate.workOf(connection, player);
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> rate.run(0, System.nanoTime(), work -> {
            work.charge(TimeUnit.HOURS.toNanos(1));
            return null;
        }));
    }
}
