package de.waterdu.atlantis.network.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link FrameRate}: the burst, the refill and its cap.
 */
class FrameRateTest {

    private static final long SECOND = 1_000_000_000L;

    /**
     * Checks that a client can send the burst at once, and that the next frame is dropped.
     */
    @Test
    void theBurstPassesAndTheNextFrameIsDropped() {
        var rate = new FrameRate();

        for (var i = 0; i < FrameRate.BURST; i++) {
            assertThat(rate.tryAcquire(0)).as("frame %d", i).isTrue();
        }

        assertThat(rate.tryAcquire(0)).isFalse();
    }

    /**
     * Checks that the bucket refills at {@link FrameRate#FRAMES_PER_SECOND}, and never past {@link FrameRate#BURST}.
     */
    @Test
    void theBucketRefillsUpToTheBurst() {
        var rate = new FrameRate();
        for (var i = 0; i < FrameRate.BURST; i++) {
            rate.tryAcquire(0);
        }

        var passed = 0;
        for (var i = 0; i < FrameRate.BURST; i++) {
            if (rate.tryAcquire(SECOND)) {
                passed++;
            }
        }

        assertThat(passed).isEqualTo(FrameRate.FRAMES_PER_SECOND);

        var later = 0;
        for (var i = 0; i < 2 * FrameRate.BURST; i++) {
            if (rate.tryAcquire(100 * SECOND)) {
                later++;
            }
        }

        assertThat(later).isEqualTo(FrameRate.BURST);
    }
}
