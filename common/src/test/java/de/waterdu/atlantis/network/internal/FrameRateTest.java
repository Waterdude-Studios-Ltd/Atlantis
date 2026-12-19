package de.waterdu.atlantis.network.internal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link FrameRate}: the burst, the refill and its cap, the bad frames that frames above the rate count, the
 * check of a unit before a send, and the headroom of the server over the client.
 */
class FrameRateTest {

    private static final long SECOND = 1_000_000_000L;

    private static final int FLOOD = 1000;

    /**
     * Checks that a side can send the burst at once, and that the next frame is dropped.
     */
    @Test
    void theBurstPassesAndTheNextFrameIsDropped() {
        var rate = FrameRate.forReceiving();

        for (var i = 0; i < FrameRate.RECEIVE_BURST; i++) {
            assertThat(rate.acquire(0)).as("frame %d", i).isEqualTo(FrameRate.Result.PASS);
        }

        assertThat(rate.acquire(0)).isNotEqualTo(FrameRate.Result.PASS);
    }

    /**
     * Checks that the bucket refills at {@link FrameRate#FRAMES_PER_SECOND}, and never past {@link FrameRate#RECEIVE_BURST}.
     */
    @Test
    void theBucketRefillsUpToTheBurst() {
        var rate = FrameRate.forReceiving();
        for (var i = 0; i < FrameRate.RECEIVE_BURST; i++) {
            rate.acquire(0);
        }

        var passed = 0;
        for (var i = 0; i < FrameRate.RECEIVE_BURST; i++) {
            if (rate.acquire(SECOND) == FrameRate.Result.PASS) {
                passed++;
            }
        }

        assertThat(passed).isEqualTo(FrameRate.FRAMES_PER_SECOND);

        var later = 0;
        for (var i = 0; i < 2 * FrameRate.RECEIVE_BURST; i++) {
            if (rate.acquire(100 * SECOND) == FrameRate.Result.PASS) {
                later++;
            }
        }

        assertThat(later).isEqualTo(FrameRate.RECEIVE_BURST);
    }

    /**
     * Checks that a burst of {@value #FLOOD} frames in one instant, such as the frames that a server gets at once after
     * a stall, counts as one bad frame.
     */
    @Test
    void aBurstCountsOneBadFrame() {
        var rate = FrameRate.forReceiving();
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
        var rate = FrameRate.forReceiving();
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
        var rate = FrameRate.forSending();

        assertThat(rate.tryAcquire(FrameRate.SEND_BURST - 10, 0)).isTrue();
        assertThat(rate.tryAcquire(20, 0)).isFalse();
        assertThat(rate.tryAcquire(10, 0)).isTrue();
        assertThat(rate.tryAcquire(1, 0)).isFalse();
    }

    /**
     * Checks that the frames of a client that keeps to its own bucket pass the bucket of the server when they reach it
     * at one instant: its full burst plus one tick of refill, and its full burst plus two seconds of refill.
     */
    @Test
    void anHonestClientIsNeverDropped() {
        for (var waitNanos : new long[] {SECOND / 20, 2 * SECOND}) {
            var client = FrameRate.forSending();
            var sent = 0;
            while (client.tryAcquire(1, 0)) {
                sent++;
            }

            while (client.tryAcquire(1, waitNanos)) {
                sent++;
            }

            var server = FrameRate.forReceiving();
            for (var i = 0; i < sent; i++) {
                assertThat(server.acquire(5 * SECOND)).as("frame %d of %d", i, sent).isEqualTo(FrameRate.Result.PASS);
            }
        }
    }
}
