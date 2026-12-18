package de.waterdu.atlantis.network.internal;

import org.junit.jupiter.api.Test;

import java.util.UUID;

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
        var player = UUID.randomUUID();
        for (var i = 0; i < 15; i++) {
            assertThat(badFrames.record(player, 1_000 + i * 1_000L)).as("bad frame %d", i + 1).isFalse();
        }

        assertThat(badFrames.record(player, 16_000)).isTrue();

        var spread = UUID.randomUUID();
        for (var i = 0; i < 16; i++) {
            assertThat(badFrames.record(spread, i * 61_000L / 15)).as("bad frame %d", i + 1).isFalse();
        }
    }

    /**
     * Checks that a bad frame exactly 60 seconds after the first no longer counts the first.
     */
    @Test
    void windowEndsAtSixtySeconds() {
        var badFrames = new BadFrames();
        var player = UUID.randomUUID();
        badFrames.record(player, 0);
        for (var i = 0; i < 14; i++) {
            badFrames.record(player, 30_000);
        }

        assertThat(badFrames.record(player, 60_000)).isFalse();
        assertThat(badFrames.record(player, 60_000)).isTrue();
    }

    /**
     * Checks that each player has a count of their own.
     */
    @Test
    void playersAreSeparate() {
        var badFrames = new BadFrames();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        for (var i = 0; i < 15; i++) {
            badFrames.record(first, i);
            badFrames.record(second, i);
        }

        assertThat(badFrames.record(first, 20)).isTrue();
        assertThat(badFrames.tracked()).isEqualTo(2);
    }

    /**
     * Checks that a player who is forgotten starts again from zero, and is not kept.
     */
    @Test
    void forgetDropsThePlayer() {
        var badFrames = new BadFrames();
        var player = UUID.randomUUID();
        for (var i = 0; i < 15; i++) {
            badFrames.record(player, i);
        }

        badFrames.forget(player);

        assertThat(badFrames.tracked()).isZero();
        assertThat(badFrames.record(player, 20)).isFalse();
    }

    /**
     * Checks that the count stays at the limit while bad frames keep coming, so that no player holds more than
     * {@link BadFrames#LIMIT} times.
     */
    @Test
    void countStaysAtTheLimit() {
        var badFrames = new BadFrames();
        var player = UUID.randomUUID();
        for (var i = 0; i < 1_000; i++) {
            badFrames.record(player, i);
        }

        assertThat(badFrames.record(player, 1_000)).isTrue();
        assertThat(badFrames.count(player)).isEqualTo(BadFrames.LIMIT);
    }
}
