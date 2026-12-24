package de.waterdu.atlantis.network.internal.frame;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.protocol.PacketFlow;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link FrameRate}: the bursts of frames and bytes, their refill and its cap, the bad frames that frames above
 * the rate count, the check of a unit before a send, and the headroom of the server over the client.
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
            assertThat(rate.acquire(1, 0)).as("frame %d", i).isEqualTo(FrameRate.Result.PASS);
        }

        assertThat(rate.acquire(1, 0)).isNotEqualTo(FrameRate.Result.PASS);
    }

    /**
     * Checks that the bucket refills at {@link FrameRate#FRAMES_PER_SECOND}, and never past {@link FrameRate#RECEIVE_BURST}.
     */
    @Test
    void theBucketRefillsUpToTheBurst() {
        var rate = FrameRate.forReceiving();
        for (var i = 0; i < FrameRate.RECEIVE_BURST; i++) {
            rate.acquire(1, 0);
        }

        var passed = 0;
        for (var i = 0; i < FrameRate.RECEIVE_BURST; i++) {
            if (rate.acquire(1, SECOND) == FrameRate.Result.PASS) {
                passed++;
            }
        }

        assertThat(passed).isEqualTo(FrameRate.FRAMES_PER_SECOND);

        var later = 0;
        for (var i = 0; i < 2 * FrameRate.RECEIVE_BURST; i++) {
            if (rate.acquire(1, 100 * SECOND) == FrameRate.Result.PASS) {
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
            if (rate.acquire(1, SECOND) == FrameRate.Result.DROP_AND_COUNT) {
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
                if (rate.acquire(1, millis * 1_000_000) == FrameRate.Result.DROP_AND_COUNT && bad.record(millis)) {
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

        assertThat(rate.tryAcquire(FrameRate.SEND_BURST - 10, 1, 0)).isTrue();
        assertThat(rate.tryAcquire(20, 1, 0)).isFalse();
        assertThat(rate.tryAcquire(10, 1, 0)).isTrue();
        assertThat(rate.tryAcquire(1, 1, 0)).isFalse();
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
            while (client.tryAcquire(1, 1, 0)) {
                sent++;
            }

            while (client.tryAcquire(1, 1, waitNanos)) {
                sent++;
            }

            var server = FrameRate.forReceiving();
            for (var i = 0; i < sent; i++) {
                assertThat(server.acquire(1, 5 * SECOND)).as("frame %d of %d", i, sent).isEqualTo(FrameRate.Result.PASS);
            }
        }
    }

    /**
     * Checks that of the messages of the largest size that come at one instant, only those within the byte burst pass,
     * although the frame burst has room for more, and that the frames that are dropped count as one bad frame.
     */
    @Test
    void theByteBurstLimitsLargeMessages() {
        var rate = FrameRate.forReceiving();
        var frames = FrameRateTest.largestMessage();
        var passed = 0L;
        var counted = 0;
        for (var message = 0; message < 10; message++) {
            for (var data : frames) {
                switch (rate.acquire(data.length, 0)) {
                    case PASS -> passed += data.length;
                    case DROP_AND_COUNT -> counted++;
                    case DROP -> {}
                }
            }
        }

        assertThat(passed).isLessThanOrEqualTo(FrameRate.RECEIVE_BYTE_BURST).isGreaterThan(FrameRate.RECEIVE_BYTE_BURST - 32_767);
        assertThat(counted).isEqualTo(1);
    }

    /**
     * Checks that the byte bucket refills at {@link FrameRate#BYTES_PER_SECOND}, and never past
     * {@link FrameRate#RECEIVE_BYTE_BURST}, also after a time of many days.
     */
    @Test
    void theByteBucketRefillsUpToTheBurst() {
        var rate = FrameRate.forReceiving();

        assertThat(rate.acquire(FrameRate.RECEIVE_BYTE_BURST, 0)).isEqualTo(FrameRate.Result.PASS);
        assertThat(rate.acquire(1, 0)).isNotEqualTo(FrameRate.Result.PASS);
        assertThat(rate.acquire(FrameRate.BYTES_PER_SECOND + 1, SECOND)).isNotEqualTo(FrameRate.Result.PASS);
        assertThat(rate.acquire(FrameRate.BYTES_PER_SECOND, SECOND)).isEqualTo(FrameRate.Result.PASS);

        var late = 100L * 24 * 3600 * SECOND;

        assertThat(rate.acquire(FrameRate.RECEIVE_BYTE_BURST + 1, late)).isNotEqualTo(FrameRate.Result.PASS);
        assertThat(rate.acquire(FrameRate.RECEIVE_BYTE_BURST, late)).isEqualTo(FrameRate.Result.PASS);
    }

    /**
     * Checks that a client can send a message of the largest size at once, and small messages right after it, that a
     * second large message is refused then, and that it goes after the time that the refill needs.
     */
    @Test
    void theLargestMessageLeavesRoomForSmallOnes() {
        var rate = FrameRate.forSending();
        var frames = FrameRateTest.largestMessage();
        var bytes = FrameRateTest.size(frames);

        assertThat(bytes).isGreaterThan(AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE);
        assertThat(rate.tryAcquire(frames.size(), bytes, 0)).isTrue();
        assertThat(rate.tryAcquire(1, 32_000, 0)).isTrue();
        assertThat(rate.tryAcquire(frames.size(), bytes, 0)).isFalse();
        assertThat(rate.tryAcquire(frames.size(), bytes, 4 * SECOND)).isTrue();
    }

    /**
     * Checks that the server takes every byte of a client that keeps to its own bucket, also when the full byte burst
     * of the client, two seconds of its refill and the hello, which its bucket does not count, come at one instant.
     */
    @Test
    void theBytesOfAnHonestClientAreNeverDropped() {
        var client = FrameRate.forSending();
        var sent = new ArrayList<byte[]>();
        for (var step = 0; step <= 40; step++) {
            var data = new byte[16_000];
            while (client.tryAcquire(1, data.length, step * SECOND / 20)) {
                sent.add(data);
            }
        }

        assertThat(FrameRateTest.size(sent)).isGreaterThan(FrameRate.SEND_BYTE_BURST + FrameRate.BYTES_PER_SECOND);

        var server = FrameRate.forReceiving();

        assertThat(server.acquire(32_767, 5 * SECOND)).isEqualTo(FrameRate.Result.PASS);

        for (var data : sent) {
            assertThat(server.acquire(data.length, 5 * SECOND)).isEqualTo(FrameRate.Result.PASS);
        }
    }

    /**
     * Checks that the limits are full again after the time that the refill of the used bytes needs, not before.
     */
    @Test
    void theLimitsAreFullAfterTheRefill() {
        var rate = FrameRate.forReceiving();

        assertThat(rate.isFull(0)).isTrue();
        assertThat(rate.acquire(2 * FrameRate.BYTES_PER_SECOND, 0)).isEqualTo(FrameRate.Result.PASS);
        assertThat(rate.isFull(2 * SECOND - 1)).isFalse();
        assertThat(rate.isFull(2 * SECOND)).isTrue();
    }

    /**
     * @return the frames of a serverbound message of the largest size
     */
    private static List<byte[]> largestMessage() {
        var body = new byte[AtlantisFrame.MAX_SERVERBOUND_MESSAGE_SIZE];
        return FrameWriter.write(FrameKind.MESSAGE, buffer -> buffer.writeBytes(body), RegistryAccess.EMPTY, PacketFlow.SERVERBOUND);
    }

    /**
     * @param frames the data of frames
     * @return the number of bytes of the frames
     */
    private static long size(List<byte[]> frames) {
        return frames.stream().mapToLong(data -> data.length).sum();
    }
}
