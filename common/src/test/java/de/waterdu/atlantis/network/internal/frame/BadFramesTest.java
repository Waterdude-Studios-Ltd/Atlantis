package de.waterdu.atlantis.network.internal.frame;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link BadFrames}.
 */
class BadFramesTest {

    /**
     * Checks that the constants are the values of the design.
     */
    @Test
    void limitsAreTheDesignValues() {
        assertThat(BadFrames.LIMIT).isEqualTo(16);
        assertThat(BadFrames.WINDOW_MILLIS).isEqualTo(60_000L);
    }

    /**
     * Checks that 15 bad frames within 60 seconds do not reach the limit, the 16th does, and 16 spread over 61 seconds
     * do not.
     */
    @Test
    void badFramesLimit() {
        var badFrames = new BadFrames();
        for (var i = 0; i < 15; i++) {
            assertThat(badFrames.record(1_000 + i * 1_000L)).as("bad frame %d", i + 1).isFalse();
        }

        assertThat(badFrames.record(16_000)).isTrue();

        var spread = new BadFrames();
        for (var i = 0; i < 16; i++) {
            assertThat(spread.record(i * 61_000L / 15)).as("bad frame %d", i + 1).isFalse();
        }
    }

    /**
     * Checks that a bad frame exactly 60 seconds after the first no longer counts the first.
     */
    @Test
    void windowEndsAtSixtySeconds() {
        var badFrames = new BadFrames();
        badFrames.record(0);
        for (var i = 0; i < 14; i++) {
            badFrames.record(30_000);
        }

        assertThat(badFrames.record(60_000)).isFalse();
        assertThat(badFrames.record(60_000)).isTrue();
    }

    /**
     * Checks that the times out of the window are dropped at the next record, so an old burst holds nothing.
     */
    @Test
    void expiredTimesAreDropped() {
        var badFrames = new BadFrames();
        for (var i = 0; i < 15; i++) {
            badFrames.record(i);
        }

        assertThat(badFrames.record(100_000)).isFalse();
        assertThat(badFrames.count()).isEqualTo(1);
    }

    /**
     * Checks that each counter counts on its own.
     */
    @Test
    void countersAreSeparate() {
        var first = new BadFrames();
        var second = new BadFrames();
        for (var i = 0; i < 15; i++) {
            first.record(i);
        }

        assertThat(second.record(20)).isFalse();
        assertThat(first.record(20)).isTrue();
    }

    /**
     * Checks that the counter keeps no state outside its instance, so nothing keeps a player after their connection
     * goes: the only static fields are the constants.
     */
    @Test
    void keepsNoGlobalState() {
        var statics = Arrays.stream(BadFrames.class.getDeclaredFields())
            .filter(field -> Modifier.isStatic(field.getModifiers()))
            .toList();

        assertThat(statics).allSatisfy(field -> {
            assertThat(Modifier.isFinal(field.getModifiers())).isTrue();
            assertThat(field.getType().isPrimitive()).isTrue();
        });
    }

    /**
     * Checks that the count stays at the limit while bad frames keep coming, so that a counter holds at most
     * {@link BadFrames#LIMIT} times.
     */
    @Test
    void countStaysAtTheLimit() {
        var badFrames = new BadFrames();
        for (var i = 0; i < 1_000; i++) {
            badFrames.record(i);
        }

        assertThat(badFrames.record(1_000)).isTrue();
        assertThat(badFrames.count()).isEqualTo(BadFrames.LIMIT);
    }
}
