package de.waterdu.atlantis.network.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link FrameRate}: the burst, the refill and its cap, the bad frames that frames above the rate count, and the
 * check of a unit before a send.
 */
class FrameRateTest {

    private static final long SECOND = 1_000_000_000L;

    private static final int FLOOD = 1000;

    /**
     * Checks that a side can send the burst at once, and that the next frame is dropped.
     */
    @Test
    void theBurstPassesAndTheNextFrameIsDropped() {
        var rate = new FrameRate();

        for (var i = 0; i < FrameRate.BURST; i++) {
            assertThat(rate.acquire(0)).as("frame %d", i).isEqualTo(FrameRate.Result.PASS);
        }

        assertThat(rate.acquire(0)).isNotEqualTo(FrameRate.Result.PASS);
    }

    /**
     * Checks that the bucket refills at {@link FrameRate#FRAMES_PER_SECOND}, and never past {@link FrameRate#BURST}.
     */
    @Test
    void theBucketRefillsUpToTheBurst() {
        var rate = new FrameRate();
        for (var i = 0; i < FrameRate.BURST; i++) {
            rate.acquire(0);
        }

        var passed = 0;
        for (var i = 0; i < FrameRate.BURST; i++) {
            if (rate.acquire(SECOND) == FrameRate.Result.PASS) {
                passed++;
            }
        }

        assertThat(passed).isEqualTo(FrameRate.FRAMES_PER_SECOND);

        var later = 0;
        for (var i = 0; i < 2 * FrameRate.BURST; i++) {
            if (rate.acquire(100 * SECOND) == FrameRate.Result.PASS) {
                later++;
            }
        }

        assertThat(later).isEqualTo(FrameRate.BURST);
    }

    /**
     * Checks that a burst of {@value #FLOOD} frames in one instant, such as the frames that a server gets at once after
     * a stall, counts as one bad frame.
     */
    @Test
    void aBurstCountsOneBadFrame() {
        var rate = new FrameRate();
        var bad = new BadFrames();

        for (var i = 0; i < FLOOD; i++) {
            if (rate.acquire(SECOND) == FrameRate.Result.DROP_AND_COUNT) {
                bad.record(1000);
            }
        }

        assertThat(bad.count()).isEqualTo(1);
    }

    /**
     * Checks that a client that stays above the rate counts one bad frame each second, so that it reaches the bad frame
     * limit after {@link BadFrames#LIMIT} seconds.
     */
    @Test
    void aSustainedFloodReachesTheLimit() {
        var rate = new FrameRate();
        var bad = new BadFrames();
        var limitReachedAt = -1L;

        for (var millis = 0L; millis <= 20_000 && limitReachedAt < 0; millis++) {
            for (var i = 0; i < 2; i++) {
                if (rate.acquire(millis * 1_000_000) == FrameRate.Result.DROP_AND_COUNT && bad.record(millis)) {
                    limitReachedAt = millis;
                }
            }
        }

        assertThat(limitReachedAt).isBetween(15_000L, 18_000L);
    }

    /**
     * Checks that a unit of frames that a side sends takes all its frames or none.
     */
    @Test
    void aUnitTakesAllItsFramesOrNone() {
        var rate = new FrameRate();

        assertThat(rate.tryAcquire(FrameRate.BURST - 10, 0)).isTrue();
        assertThat(rate.tryAcquire(20, 0)).isFalse();
        assertThat(rate.tryAcquire(10, 0)).isTrue();
        assertThat(rate.tryAcquire(1, 0)).isFalse();
    }
}
