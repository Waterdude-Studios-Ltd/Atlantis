package de.waterdu.atlantis.network.internal.frame;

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

    /**
     * Checks that the text of an error holds no line break or other control character of a peer, so that a client cannot
     * write lines of its own into the log.
     */
    @Test
    void theTextOfAnErrorIsOneLine() {
        var text = HandlerFaults.describe(new BadFrameException("sent the unknown MESSAGE a:b\r\n[Server] fake\u2028line\u001B[31m"));

        assertThat(text).endsWith("a:b??[Server] fake?line?[31m");
    }
}
