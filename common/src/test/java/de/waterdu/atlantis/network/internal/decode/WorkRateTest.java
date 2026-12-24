package de.waterdu.atlantis.network.internal.decode;

import de.waterdu.atlantis.test.LogCapture;
import io.netty.handler.codec.DecoderException;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Tests {@link WorkRate} with clocks of its own: a burst of 300 milliseconds, and 30 milliseconds each second.
 */
class WorkRateTest {

    private final WorkRate rate = new WorkRate(() -> this.cpu, () -> TimeUnit.MILLISECONDS.toNanos(300), () -> TimeUnit.MILLISECONDS.toNanos(30),
        () -> TimeUnit.MILLISECONDS.toNanos(this.message));

    private long cpu = 7L;

    private long message = 50L;

    private long now = 1L;

    /**
     * Checks that a player can use the burst at once, that then no decode starts, and that the refusal tells the seconds
     * after which one does.
     */
    @Test
    void theBurstComesOnceAndThenTheRate() {
        for (var i = 0; i < 6; i++) {
            this.decode(50L);
        }

        this.assertRefused("in 2 seconds");
        this.pass(1_000L);
        this.assertRefused("in 1 second.");
        this.pass(1_000L);
        this.decode(50L);
        this.assertRefused("in 2 seconds");
    }

    /**
     * Checks that a client that tries again all the time waits no longer than one that waits, for a message that needs the
     * longest time of a decode.
     */
    @Test
    void triesDoNotMakeTheWaitLonger() {
        this.decode(300L);

        var tries = 0;
        while (!this.tryDecode(50L)) {
            tries++;
            this.pass(10L);
        }

        assertThat(tries).isBetween(160, 170);
    }

    /**
     * Checks that the time of a decode that fails counts, and the time that it charged.
     */
    @Test
    void theTimeOfABadMessageCounts() {
        assertThatExceptionOfType(DecoderException.class).isThrownBy(() -> this.rate.run(0, this.now, work -> {
            this.cpu += TimeUnit.MILLISECONDS.toNanos(231);
            work.charge(TimeUnit.MILLISECONDS.toNanos(20));
            throw new DecoderException("not valid");
        })).withMessage("not valid");

        this.assertRefused("in 1 second.");
    }

    /**
     * Checks that a decode with a very long time does not lock the player out for long.
     */
    @Test
    void theDebtHasALimit() {
        this.decode(60_000L);
        this.assertRefused("in 12 seconds");
        this.pass(12_000L);
        this.decode(1L);
    }

    /**
     * Checks that the limit is full at the start, and again after the time that the burst needs.
     */
    @Test
    void theLimitIsFullAgainAfterAWhile() {
        assertThat(this.rate.isFull(this.now)).isTrue();

        this.decode(300L);

        assertThat(this.rate.isFull(this.now + TimeUnit.SECONDS.toNanos(9))).isFalse();
        assertThat(this.rate.isFull(this.now + TimeUnit.SECONDS.toNanos(11))).isTrue();
    }

    /**
     * Checks that another thread, such as the server tick, does not wait for a decode.
     */
    @Test
    void aDecodeDoesNotHoldTheLimit() {
        var full = this.rate.run(0, this.now, work -> CompletableFuture.supplyAsync(() -> this.rate.isFull(this.now)).orTimeout(60, TimeUnit.SECONDS).join());

        assertThat(full).isTrue();
    }

    /**
     * Checks that a decode gets a counter that ends it after the longest time of a decode.
     */
    @Test
    void aDecodeThatTakesTooLongEnds() {
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.rate.run(0, this.now, work -> {
            for (var i = 0; i < 1_000; i++) {
                this.cpu += TimeUnit.MILLISECONDS.toNanos(1);
                work.step(DecodeWork.STEPS_PER_CHECK);
            }

            return null;
        })).withMessageContaining("Send less");
        assertThat(this.cpu).isLessThan(TimeUnit.MILLISECONDS.toNanos(60));
    }

    /**
     * Checks that the longest time of one message decides when a decode starts and ends.
     */
    @Test
    void theTimeOfOneMessageCanChange() {
        this.message = 200L;
        this.decode(150L);
        this.assertRefused("in 2 seconds");
        this.message = 100L;
        this.rate.run(0, this.now, work -> {
            this.cpu += TimeUnit.MILLISECONDS.toNanos(100);
            work.step(DecodeWork.STEPS_PER_CHECK);
            this.cpu++;
            assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> work.step(DecodeWork.STEPS_PER_CHECK))
                .satisfies(problem -> assertThat(problem.advice()).contains("network_decode_message_millis"));
            return null;
        });
    }

    /**
     * Checks that a JVM that stops to give the CPU time does not turn the limit off: the clock changes to the time that
     * passes for good, with one line in the log.
     */
    @Test
    void theClockChangesWhenThereIsNoCpuTime() {
        var times = new long[] {5L, -1L, 7L};
        var next = new int[1];
        var clock = WorkRate.withFallback(() -> times[next[0]++], () -> 100L);
        try (var log = LogCapture.atlantis()) {
            assertThat(clock.getAsLong()).isEqualTo(5L);
            assertThat(clock.getAsLong()).isEqualTo(100L);
            assertThat(clock.getAsLong()).isEqualTo(100L);
            assertThat(log.events(Level.WARN)).hasSize(1);
        }
    }

    /**
     * Checks that the log gets one line for the dropped messages of a minute, with the number of those before it.
     */
    @Test
    void droppedMessagesGetOneLineEachMinute() {
        assertThat(this.rate.recordDrop(this.now)).isZero();
        assertThat(this.rate.recordDrop(this.now)).isEqualTo(-1);
        assertThat(this.rate.recordDrop(this.now)).isEqualTo(-1);
        assertThat(this.rate.recordDrop(this.now + TimeUnit.SECONDS.toNanos(61))).isEqualTo(2);
    }

    /**
     * Runs a decode.
     *
     * @param millis the CPU time that it takes
     */
    private void decode(long millis) {
        assertThat(this.tryDecode(millis)).isTrue();
    }

    /**
     * Runs a decode if the limit allows it.
     *
     * @param millis the CPU time that it takes
     * @return {@code true} if it ran
     */
    private boolean tryDecode(long millis) {
        try {
            this.rate.run(0, this.now, work -> this.cpu += TimeUnit.MILLISECONDS.toNanos(millis));
            return true;
        } catch (OverworkException e) {
            return false;
        }
    }

    /**
     * Checks that no decode starts now.
     *
     * @param wait the wait that the refusal tells
     */
    private void assertRefused(String wait) {
        assertThatExceptionOfType(OverworkException.class).isThrownBy(() -> this.rate.run(0, this.now, work -> {
            throw new AssertionError("The decode ran.");
        })).withMessageContaining(wait);
    }

    /**
     * Lets time pass.
     *
     * @param millis the time in milliseconds
     */
    private void pass(long millis) {
        this.now += TimeUnit.MILLISECONDS.toNanos(millis);
    }
}
