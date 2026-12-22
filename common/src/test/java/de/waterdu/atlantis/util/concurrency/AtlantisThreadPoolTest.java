package de.waterdu.atlantis.util.concurrency;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the task submission, scheduling, error handling and shutdown of {@link AtlantisThreadPool}.
 */
class AtlantisThreadPoolTest {

    private final List<AtlantisThreadPool> pools = new ArrayList<>();

    /**
     * Creates a pool of two daemon threads. The pool stops after the test.
     *
     * @return the pool
     */
    private AtlantisThreadPool pool() {
        var pool = AtlantisThreadPool.createNewThreadPool("Atlantis Test", 2, true);
        this.pools.add(pool);
        return pool;
    }

    /**
     * Stops every pool that the test created.
     */
    @AfterEach
    void shutdown() {
        this.pools.forEach(pool -> pool.getPool().shutdownNow());
    }

    /**
     * Checks that a submitted task runs on a daemon thread with the name of the pool.
     */
    @Test
    void submitRunsOnANamedDaemonThread() throws Exception {
        var thread = new java.util.concurrent.atomic.AtomicReference<Thread>();

        this.pool().submit(() -> thread.set(Thread.currentThread())).get(60, TimeUnit.SECONDS);

        assertThat(thread.get().getName()).isEqualTo("Atlantis Test Scheduled Thread Pool (worker 1)");
        assertThat(thread.get().isDaemon()).isTrue();
    }

    /**
     * Checks that the future of a submitted callable completes with its value.
     */
    @Test
    void submitCallableReturnsItsValue() throws Exception {
        assertThat(this.pool().submit(() -> 42, -1).get(60, TimeUnit.SECONDS)).isEqualTo(42);
    }

    /**
     * Checks that a failed callable completes with its fallback, and a failed runnable completes with
     * {@code null}, when the pool catches errors.
     */
    @Test
    void caughtErrorsReturnTheFallback() throws Exception {
        var pool = this.pool();

        var callable = pool.submit(() -> {
            throw new IllegalStateException("expected");
        }, -1);
        var runnable = pool.submit(() -> {
            throw new IllegalStateException("expected");
        });

        assertThat(callable.get(60, TimeUnit.SECONDS)).isEqualTo(-1);
        assertThat(runnable.get(60, TimeUnit.SECONDS)).isNull();
    }

    /**
     * Checks that the future fails with the error of the task when the pool does not catch errors.
     */
    @Test
    void uncaughtErrorsPropagateToTheFuture() {
        var pool = this.pool().shouldCatchErrors(false);

        var future = pool.submit(() -> {
            throw new IllegalStateException("expected");
        }, -1);

        assertThatThrownBy(() -> future.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(IllegalStateException.class);
    }

    /**
     * Checks that a scheduled task does not complete before its delay.
     */
    @Test
    void scheduleWaitsForTheDelay() throws Exception {
        var start = System.nanoTime();

        this.pool().schedule(() -> {}, 100).get(60, TimeUnit.SECONDS);

        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isGreaterThanOrEqualTo(90);
    }

    /**
     * Checks that a task scheduled at a fixed rate runs more than once.
     */
    @Test
    void scheduleAtFixedRateRepeats() throws Exception {
        var latch = new CountDownLatch(3);

        var future = this.pool().scheduleAtFixedRate(latch::countDown, 0, 10, TimeUnit.MILLISECONDS);

        assertThat(latch.await(60, TimeUnit.SECONDS)).isTrue();
        future.cancel(false);
    }

    /**
     * Checks that {@link AtlantisThreadPool#repeatUntilComplete} stops after the task returns {@code true}.
     */
    @Test
    void repeatUntilCompleteStopsOnTrue() throws Exception {
        var calls = new AtomicInteger();
        var done = new CountDownLatch(1);

        this.pool().repeatUntilComplete(() -> {
            if (calls.incrementAndGet() == 3) {
                done.countDown();
                return true;
            }
            return false;
        }, 5);

        assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(50);
        assertThat(calls).hasValue(3);
    }

    /**
     * Checks that canceling the future of {@link AtlantisThreadPool#repeatUntilComplete} after the first call stops
     * the repetition.
     *
     * @throws Exception if the wait is interrupted
     */
    @Test
    void cancellingTheFutureOfRepeatUntilCompleteStopsIt() throws Exception {
        var calls = new AtomicInteger();
        var first = new CountDownLatch(1);

        var future = this.pool().repeatUntilComplete(() -> {
            calls.incrementAndGet();
            first.countDown();
            return false;
        }, 5);
        assertThat(first.await(60, TimeUnit.SECONDS)).isTrue();
        future.cancel(false);
        var afterCancel = calls.get();
        Thread.sleep(100);

        assertThat(calls.get()).isLessThanOrEqualTo(afterCancel + 1);
    }

    /**
     * Checks that {@link AtlantisThreadPool#repeatUntilComplete} stops after the task throws.
     */
    @Test
    void repeatUntilCompleteStopsOnError() throws Exception {
        var calls = new AtomicInteger();

        this.pool().repeatUntilComplete(() -> {
            calls.incrementAndGet();
            throw new IllegalStateException("expected");
        }, 5);

        Thread.sleep(100);
        assertThat(calls).hasValue(1);
    }

    /**
     * Checks that {@link AtlantisThreadPool#shutdownAll()} stops only the pools that are not kept alive.
     */
    @Test
    void shutdownAllOnlyStopsPoolsThatAreNotKeptAlive() {
        var kept = this.pool();
        var stopped = this.pool().keepAlive(false);

        AtlantisThreadPool.shutdownAll();

        assertThat(kept.getPool().isShutdown()).isFalse();
        assertThat(stopped.getPool().isShutdown()).isTrue();
    }

    /**
     * Checks that {@link AtlantisThreadPool#shutdownAll()} knows every pool, also when many threads create pools at
     * the same time.
     *
     * @throws Exception if a thread is interrupted
     */
    @Test
    void shutdownAllKnowsPoolsThatThreadsCreateAtTheSameTime() throws Exception {
        var threads = 8;
        var start = new CountDownLatch(1);
        var created = new ArrayList<List<AtlantisThreadPool>>();
        var workers = new ArrayList<Thread>();
        for (var i = 0; i < threads; i++) {
            var own = new ArrayList<AtlantisThreadPool>();
            created.add(own);
            var worker = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }

                for (var j = 0; j < 250; j++) {
                    own.add(AtlantisThreadPool.createNewThreadPool("Atlantis Test", 1, true).keepAlive(false));
                }
            });
            workers.add(worker);
            worker.start();
        }

        start.countDown();

        for (var worker : workers) {
            worker.join();
        }

        created.forEach(this.pools::addAll);

        AtlantisThreadPool.shutdownAll();

        assertThat(this.pools).hasSize(threads * 250).allMatch(pool -> pool.getPool().isShutdown());
    }

    /**
     * Checks that {@link AtlantisThreadPool#setSize} changes the core pool size.
     */
    @Test
    void setSize() {
        assertThat(this.pool().setSize(5).getPool().getCorePoolSize()).isEqualTo(5);
    }
}
