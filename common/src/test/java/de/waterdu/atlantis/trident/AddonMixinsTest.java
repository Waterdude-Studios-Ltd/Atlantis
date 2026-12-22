package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests when {@link AddonMixins} keeps the mixin configs of addons for later and when it adds them.
 */
class AddonMixinsTest {

    private static final long WAIT_SECONDS = 60;

    /**
     * Drops the configs that a test kept.
     */
    @AfterEach
    void clearDeferred() {
        AddonMixins.clearDeferred();
    }

    /**
     * Checks that a thread that selects configs, as Mixin does on another mod loading thread, does not stop this
     * thread from adding the configs that were kept for later.
     */
    @Test
    void anotherSelectingThreadDoesNotStopTheAdd() throws InterruptedException {
        var selecting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var other = new Thread(() -> AddonMixins.whileSelecting(() -> {
            selecting.countDown();
            AddonMixinsTest.await(release);
            return null;
        }));
        other.start();

        try {
            assertThat(selecting.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            AddonMixins.defer(Map.of("kept.mixins.json", "kept"));
            var added = new LinkedHashMap<String, String>();
            AddonMixins.registerDeferred(added::putAll);

            assertThat(AddonMixins.isSelecting()).isFalse();
            assertThat(added).containsExactly(Map.entry("kept.mixins.json", "kept"));
        } finally {
            release.countDown();
            other.join();
        }
    }

    /**
     * Checks that the thread that selects configs keeps them, and that the same thread adds them after it stops
     * selecting.
     */
    @Test
    void theSelectingThreadKeepsTheConfigsUntilItStops() {
        AddonMixins.defer(Map.of("kept.mixins.json", "kept"));
        var added = new LinkedHashMap<String, String>();
        AddonMixins.whileSelecting(() -> {
            AddonMixins.registerDeferred(added::putAll);
            return null;
        });

        assertThat(added).isEmpty();

        AddonMixins.registerDeferred(added::putAll);

        assertThat(added).containsExactly(Map.entry("kept.mixins.json", "kept"));
    }

    /**
     * Waits for a latch, at most {@value #WAIT_SECONDS} seconds.
     *
     * @param latch the latch
     */
    private static void await(CountDownLatch latch) {
        try {
            latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
