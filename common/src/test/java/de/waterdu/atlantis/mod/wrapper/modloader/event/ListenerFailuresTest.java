package de.waterdu.atlantis.mod.wrapper.modloader.event;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the rate limit of {@link ListenerFailures}.
 */
class ListenerFailuresTest {

    /**
     * Checks that the first exception of a type is logged, and that repeats in the interval are not.
     */
    @Test
    void firstFailureIsLoggedAndRepeatsAreNot() {
        var failures = new ListenerFailures();

        assertThat(failures.record(IllegalStateException.class, 0)).isZero();

        for (var tick = 1; tick <= 100; tick++) {
            assertThat(failures.record(IllegalStateException.class, tick * 50_000_000L)).isEqualTo(ListenerFailures.SUPPRESSED);
        }
    }

    /**
     * Checks that a failure after the interval is logged with the number of failures that were not logged.
     */
    @Test
    void failureAfterIntervalReportsTheSuppressedCount() {
        var failures = new ListenerFailures();
        failures.record(IllegalStateException.class, 0);
        failures.record(IllegalStateException.class, 1);
        failures.record(IllegalStateException.class, 2);

        assertThat(failures.record(IllegalStateException.class, ListenerFailures.INTERVAL_NANOS)).isEqualTo(2);
        assertThat(failures.record(IllegalStateException.class, ListenerFailures.INTERVAL_NANOS + 1)).isEqualTo(ListenerFailures.SUPPRESSED);
    }

    /**
     * Checks that each exception type has its own limit.
     */
    @Test
    void eachTypeHasItsOwnLimit() {
        var failures = new ListenerFailures();

        assertThat(failures.record(IllegalStateException.class, 0)).isZero();
        assertThat(failures.record(NullPointerException.class, 1)).isZero();
        assertThat(failures.record(IllegalStateException.class, 2)).isEqualTo(ListenerFailures.SUPPRESSED);
    }
}
