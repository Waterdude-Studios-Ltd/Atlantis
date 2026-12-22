package de.waterdu.atlantis.trident;

import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.TestModLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the undo order, the failure count and the caller attribution of {@link AddonContext}.
 */
@ExtendWith(AtlantisTestEnvironment.class)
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
        assertThat(started.await(60, TimeUnit.SECONDS)).isTrue();

        context.teardown();

        assertThat(interrupted.await(60, TimeUnit.SECONDS)).isTrue();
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
        var thread = executor.submit(Thread::currentThread).get(60, TimeUnit.SECONDS);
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
     * Checks that the stop of a server ends the tasks of a pool, and that the pool that the setup made takes tasks
     * again in the next world, as in a single player session.
     *
     * @param loader the test loader
     * @throws Exception if a task fails or the test thread is interrupted
     */
    @Test
    void aPoolWorksInEachWorld(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var context = AddonContext.of("addon_worlds");
        var executor = context.executor("addon-worlds", 1);
        for (var world = 0; world < 3; world++) {
            var finished = new CountDownLatch(1);
            var thread = executor.submit(Thread::currentThread).get(60, TimeUnit.SECONDS);
            executor.execute(() -> {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return;
                }
                finished.countDown();
            });

            AddonContext.stopExecutors();

            assertThat(finished.getCount()).isZero();
            thread.join(60_000);
            assertThat(thread.isAlive()).isFalse();
            assertThat(thread.getName()).isEqualTo("addon-worlds-1");
            assertThat(executor.isShutdown()).isFalse();
            assertThat(context.isLive()).isTrue();
        }

        context.teardown();

        assertThat(executor.isTerminated()).isTrue();
        assertThatThrownBy(() -> executor.submit(() -> {})).isInstanceOf(RejectedExecutionException.class);
    }

    /**
     * Checks that a task that queues itself again ends when the server stops, and does not continue in the next world.
     *
     * @param loader the test loader
     * @throws Exception if the test thread is interrupted
     */
    @Test
    void aTaskThatQueuesItselfEndsWithTheServer(TestModLoader loader) throws Exception {
        loader.dedicatedServer(false);
        var executor = AddonContext.of("addon_repeat").executor("addon-repeat", 1);
        var started = new CountDownLatch(1);
        var rejected = new CountDownLatch(1);
        var task = new Runnable() {

            /**
             * Queues itself again.
             */
            @Override
            public void run() {
                started.countDown();
                try {
                    Thread.sleep(20);
                    executor.execute(this);
                } catch (InterruptedException | RejectedExecutionException e) {
                    rejected.countDown();
                }
            }
        };
        executor.execute(task);
        assertThat(started.await(60, TimeUnit.SECONDS)).isTrue();

        AddonContext.stopExecutors();

        assertThat(rejected.await(60, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * Checks that a teardown closes a pool that never had a thread.
     */
    @Test
    void aTeardownClosesAnIdlePool() {
        var context = AddonContext.of("addon_idle");
        var executor = context.executor("addon-idle", 1);

        context.teardown();

        assertThat(executor.isShutdown()).isTrue();
        assertThat(executor.isTerminated()).isTrue();
        assertThatThrownBy(() -> executor.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
    }

    /**
     * Checks that a pool that the addon still holds after its teardown does not keep its context in memory.
     *
     * @throws InterruptedException if the test thread is interrupted
     */
    @Test
    void aHeldPoolDoesNotHoldTheContext() throws InterruptedException {
        var context = AddonContext.of("addon_held");
        var executor = context.executor("addon-held", 1);
        executor.execute(() -> {});
        AddonContext.detach("addon_held");
        context.teardown();
        var reference = new WeakReference<>(context);
        context = null;

        for (var i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }

        assertThat(reference.get()).isNull();
        assertThat(executor.isShutdown()).isTrue();
    }

    /**
     * Checks that the pools of a dedicated server take no more tasks after the server stopped, because the process
     * ends.
     *
     * @param loader the test loader
     */
    @Test
    void aPoolOfADedicatedServerClosesWithTheServer(TestModLoader loader) {
        loader.dedicatedServer(true);
        var executor = AddonContext.of("addon_dedicated").executor("addon-dedicated", 1);

        AddonContext.stopExecutors();

        assertThat(executor.isShutdown()).isTrue();
        assertThatThrownBy(() -> executor.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
    }
}
