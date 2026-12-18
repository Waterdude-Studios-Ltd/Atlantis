package de.waterdu.atlantis.network.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link HandlerFaults}.
 */
class HandlerFaultsTest {

    /**
     * Checks that of 100 faults in a row only the first is logged, and that the first fault after the interval is
     * logged with the number of faults that were not.
     */
    @Test
    void logsAtMostOnceEachInterval() {
        var faults = new HandlerFaults();

        assertThat(faults.record(1_000)).isZero();
        for (var i = 1; i < 100; i++) {
            assertThat(faults.record(1_000 + i * 100L)).as("fault %d", i + 1).isEqualTo(-1);
        }

        assertThat(faults.logged()).isEqualTo(1);
        assertThat(faults.record(1_000 + HandlerFaults.LOG_INTERVAL_MILLIS - 1)).isEqualTo(-1);
        assertThat(faults.record(1_000 + HandlerFaults.LOG_INTERVAL_MILLIS)).isEqualTo(100);
        assertThat(faults.logged()).isEqualTo(2);
        assertThat(faults.record(1_000 + 2 * HandlerFaults.LOG_INTERVAL_MILLIS)).isZero();
    }
}
