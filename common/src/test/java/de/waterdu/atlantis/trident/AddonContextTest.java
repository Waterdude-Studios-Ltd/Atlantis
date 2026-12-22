package de.waterdu.atlantis.trident;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the undo order, the failure count and the caller attribution of {@link AddonContext}.
 */
class AddonContextTest {

    /**
     * Removes the contexts and owners that a test made.
     */
    @AfterEach
    void clearAddonState() {
        AddonContext.clearForTesting();
        AddonOwnership.clearForTesting();
    }

    /**
     * Checks that teardown runs the undo actions in reverse order of recording.
     */
    @Test
    void teardownRunsUndoActionsInReverseOrder() {
        var context = AddonContext.of("addon_order");
        var order = new ArrayList<Integer>();
        for (var i = 0; i < 4; i++) {
            var index = i;
            context.record(() -> order.add(index));
        }

        assertThat(context.size()).isEqualTo(4);
        assertThat(context.teardown()).isZero();

        assertThat(order).containsExactly(3, 2, 1, 0);
        assertThat(context.size()).isZero();
        assertThat(context.isLive()).isFalse();
    }

    /**
     * Checks that teardown counts the undo actions that throw and still runs the others.
     */
    @Test
    void teardownCountsFailuresAndContinues() {
        var context = AddonContext.of("addon_failures");
        var order = new ArrayList<String>();
        context.record(() -> order.add("first"));
        context.record(() -> {
            throw new IllegalStateException("fails");
        });
        context.record(() -> order.add("third"));
        context.record(() -> {
            throw new NoClassDefFoundError("fails");
        });

        assertThat(context.teardown()).isEqualTo(2);
        assertThat(order).containsExactly("third", "first");
    }

    /**
     * Checks that a forgotten action does not run at the teardown, and that only that action is forgotten.
     */
    @Test
    void aForgottenActionDoesNotRun() {
        var context = AddonContext.of("addon_forget");
        var order = new ArrayList<String>();
        Runnable first = () -> order.add("first");
        Runnable second = () -> order.add("second");
        context.record(first);
        context.record(second);

        assertThat(context.forget(first)).isTrue();
        assertThat(context.forget(first)).isFalse();
        assertThat(context.teardown()).isZero();
        assertThat(order).containsExactly("second");
    }

    /**
     * Checks that only the first teardown runs the undo actions.
     */
    @Test
    void secondTeardownDoesNothing() {
        var context = AddonContext.of("addon_twice");
        var runs = new ArrayList<String>();
        context.record(() -> runs.add("undo"));

        context.teardown();

        assertThat(context.teardown()).isZero();
        assertThat(runs).containsExactly("undo");
    }

    /**
     * Checks that an undo action recorded after teardown runs at once.
     */
    @Test
    void recordAfterTeardownRunsAtOnce() {
        var context = AddonContext.of("addon_late");
        context.teardown();
        var runs = new ArrayList<String>();

        context.record(() -> runs.add("late"));

        assertThat(runs).containsExactly("late");
        assertThat(context.size()).isZero();
    }

    /**
     * Checks that {@link AddonContext#recordForCaller(Runnable)} records in the context of the calling addon, and does
     * nothing when no addon makes the call.
     */
    @Test
    void recordForCallerUsesTheCallingAddon() {
        var runs = new ArrayList<String>();

        var none = AddonContext.recordForCaller(() -> runs.add("none"));
        var owner = AddonOwnership.runAs("addon_caller", () -> AddonContext.recordForCaller(() -> runs.add("addon")));

        assertThat(none).isNull();
        assertThat(owner).isEqualTo("addon_caller");
        assertThat(AddonContext.find("addon_caller")).isNotNull();
        assertThat(AddonContext.of("addon_caller").teardown()).isZero();
        assertThat(runs).containsExactly("addon");
    }

    /**
     * Checks that {@link AddonContext#detach(String)} removes the context, so that the next call to
     * {@link AddonContext#of(String)} gives a new live context.
     */
    @Test
    void detachGivesANewContext() {
        var first = AddonContext.of("addon_detach");

        assertThat(AddonContext.detach("addon_detach")).isSameAs(first);
        assertThat(AddonContext.find("addon_detach")).isNull();
        assertThat(AddonContext.of("addon_detach")).isNotSameAs(first);
    }

    /**
     * Checks that teardown interrupts the threads of the context, and that no thread can start after teardown.
     *
     * @throws InterruptedException if the test thread is interrupted while it waits
     */
    @Test
    void teardownInterruptsThreads() throws InterruptedException {
        var context = AddonContext.of("addon_thread");
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var thread = context.thread("addon-test", () -> {
            started.countDown();

            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(1));
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        context.teardown();

        assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(thread.isAlive()).isFalse();
        assertThatThrownBy(() -> context.thread("late", () -> {})).isInstanceOf(IllegalStateException.class);
    }

    /**
     * Checks that the thread pool of an addon has named daemon threads, finishes its tasks on teardown, and cannot be
     * made after teardown.
     *
     * @throws Exception if a task fails or the test thread is interrupted
     */
    @Test
    void teardownStopsThePoolAfterItsTasks() throws Exception {
        var context = AddonContext.of("addon_pool");
        var executor = context.executor("addon-pool", 2);
        var thread = executor.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
        var finished = new CountDownLatch(1);
        executor.submit(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            finished.countDown();
        });

        context.teardown();

        assertThat(thread.getName()).isEqualTo("addon-pool-1");
        assertThat(thread.isDaemon()).isTrue();
        assertThat(finished.getCount()).isZero();
        assertThat(executor.isShutdown()).isTrue();
        assertThatThrownBy(() -> context.executor("late", 1)).isInstanceOf(IllegalStateException.class);
    }

    /**
     * Checks that the stop of the server stops the thread pools of an addon that stays set up.
     */
    @Test
    void serverStopStopsThePools() {
        var context = AddonContext.of("addon_stop_pool");
        var executor = context.executor("addon-stop", 1);

        AddonContext.stopExecutors();

        assertThat(executor.isShutdown()).isTrue();
        assertThat(context.isLive()).isTrue();
    }
}
